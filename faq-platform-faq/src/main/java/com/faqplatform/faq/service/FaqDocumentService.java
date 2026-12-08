package com.faqplatform.faq.service;

import com.faqplatform.core.audit.AuditAction;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.model.LlmCompletion;
import com.faqplatform.core.model.LlmRequest;
import com.faqplatform.core.pipeline.PluginRegistry;
import com.faqplatform.core.spi.LlmPlugin;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 文档导入：把 txt / markdown 文档解析成段落，再生成 FAQ 草稿。
 *
 * <p>「文档 → 问答对」在这里收敛为「文档 → 分段 → 草稿」：装配了 LLM 时用模型从段落提炼问答对，
 * 未装配 LLM 时退化为「段落首行作问题、整段作答案」。生成的都是 DRAFT 状态，仍需走既有
 * 审核发布链路，不直接进线上召回——守住「答案可追溯到人工审核」的底线。</p>
 */
public class FaqDocumentService {

    private static final Logger log = LoggerFactory.getLogger(FaqDocumentService.class);
    private static final int MAX_QUESTION = 500;

    /** 单次预览/入库上限；超过时不静默截断，预览返回 total 让前端提示。 */
    private static final int MAX_PREVIEW_ITEMS = 200;

    private static final String DOC_QA_PROMPT =
            "你是 FAQ 整理助手。请根据下面这段资料提炼出最常见的一个问题和对应的标准答案，" + "严格按两行输出，第一行 Q: 问题，第二行 A: 答案，不要输出其他内容。";

    private final FaqService faqService;
    private final ObjectProvider<PluginRegistry> registryProvider;
    private final ApplicationEventPublisher eventPublisher;

    public FaqDocumentService(
            FaqService faqService,
            ObjectProvider<PluginRegistry> registryProvider,
            ApplicationEventPublisher eventPublisher) {
        this.faqService = faqService;
        this.registryProvider = registryProvider;
        this.eventPublisher = eventPublisher;
    }

    public ImportReport importDocument(long tenantId, String filename, byte[] content, String operator) {
        List<String> segments = parse(filename, content);
        List<String> questions = new ArrayList<>(segments.size());
        int created = 0;
        for (String segment : segments) {
            QaPair pair = toQaPair(tenantId, segment);
            faqService.create(
                    tenantId,
                    new FaqCommand(
                            pair.question(),
                            pair.answer(),
                            FaqDoc.AnswerType.TEXT,
                            null,
                            List.of(),
                            List.of(),
                            0,
                            false),
                    operator);
            created++;
            questions.add(pair.question());
        }
        eventPublisher.publishEvent(new FaqAuditEvent(
                tenantId,
                AuditAction.FAQ_DOC_IMPORT.name(),
                "faq:doc-import",
                "file=" + safeName(filename) + ",created=" + created,
                operator == null ? "admin" : operator));
        return new ImportReport(created, questions);
    }

    private List<String> parse(String filename, byte[] content) {
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (!name.endsWith(".txt") && !name.endsWith(".md") && !name.endsWith(".markdown")) {
            throw new BizException(ErrorCode.PARAM_INVALID, "仅支持 txt / md / markdown 文档");
        }
        if (content == null || content.length == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "文档内容为空");
        }
        String text = new String(content, StandardCharsets.UTF_8);
        List<String> segments = new ArrayList<>();
        for (String block : text.split("\\R{2,}")) {
            String trimmed = block.trim();
            if (!trimmed.isEmpty()) {
                segments.add(trimmed);
            }
        }
        if (segments.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "未解析到有效内容");
        }
        return segments;
    }

    private QaPair toQaPair(long tenantId, String segment) {
        LlmPlugin llm = llmPlugin(tenantId);
        if (llm != null) {
            try {
                LlmCompletion completion =
                        llm.complete(new LlmRequest(DOC_QA_PROMPT, tenantId, segment, List.of(), List.of(), 512), null);
                if (completion != null && completion.text() != null) {
                    QaPair pair = parseQa(completion.text());
                    if (pair != null) {
                        return pair;
                    }
                }
            } catch (RuntimeException ex) {
                log.warn("[tenant={}] 文档问答对生成失败，退化为分段草稿：{}", tenantId, ex.getMessage());
            }
        }
        return fallbackPair(segment);
    }

    private LlmPlugin llmPlugin(long tenantId) {
        PluginRegistry registry = registryProvider.getIfAvailable();
        if (registry == null) {
            return null;
        }
        try {
            return registry.llmFor(tenantId).orElse(null);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private QaPair parseQa(String text) {
        String question = null;
        String answer = null;
        for (String line : text.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.matches("^(Q|问)\\s*[:：].+")) {
                question = trimmed.replaceFirst("^(Q|问)\\s*[:：]", "").trim();
            } else if (trimmed.matches("^(A|答)\\s*[:：].+")) {
                answer = trimmed.replaceFirst("^(A|答)\\s*[:：]", "").trim();
            }
        }
        if (question == null || question.isBlank() || answer == null || answer.isBlank()) {
            return null;
        }
        return new QaPair(truncate(question), answer.trim());
    }

    private QaPair fallbackPair(String segment) {
        String[] lines = segment.split("\\R");
        String question = stripHeading(lines[0].trim());
        if (question.isEmpty()) {
            question = firstSentence(segment);
        }
        if (question.isEmpty()) {
            question = "文档内容";
        }
        return new QaPair(truncate(question), segment);
    }

    private String stripHeading(String line) {
        String stripped = line;
        while (stripped.startsWith("#")) {
            stripped = stripped.substring(1);
        }
        return stripped.trim();
    }

    private String firstSentence(String text) {
        int end = -1;
        for (char delimiter : new char[] {'。', '！', '？', '.', '!', '?'}) {
            int idx = text.indexOf(delimiter);
            if (idx > 0 && (end == -1 || idx < end)) {
                end = idx;
            }
        }
        return end <= 0 ? text.trim() : text.substring(0, end + 1).trim();
    }

    private String truncate(String question) {
        return question.length() <= MAX_QUESTION ? question : question.substring(0, MAX_QUESTION);
    }

    private String safeName(String filename) {
        return filename == null ? "" : filename.replaceAll("[\\r\\n]+", " ");
    }

    /** 导入结果：created 为生成的草稿数，questions 为对应标准问题。 */
    public record ImportReport(int created, List<String> questions) {}

    /**
     * 文档拆解预览：纯规则切分，不调用模型，保证同一份文档每次预览结果一致、可解释。
     *
     * @param strategy  BY_BLANK（空行分段）/ BY_HEADING（按标题）/ BY_LENGTH（按字数）/ QA_DIRECT（已是问答对）
     * @param maxChars  BY_LENGTH 每段上限，200–2000，默认 800
     */
    public Preview preview(long tenantId, String filename, String content, String strategy, int maxChars) {
        if (content == null || content.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "文档内容为空");
        }
        SplitStrategy mode = SplitStrategy.parse(strategy);
        List<DraftItem> items =
                switch (mode) {
                    case BY_BLANK -> byBlank(content);
                    case BY_HEADING -> byHeading(content);
                    case BY_LENGTH -> byLength(content, Math.min(Math.max(maxChars, 200), 2000));
                    case QA_DIRECT -> qaDirect(content);
                };
        if (items.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "按当前策略未解析到问答对，请换一种切分方式或检查文档格式");
        }
        int total = items.size();
        if (total > MAX_PREVIEW_ITEMS) {
            items = new ArrayList<>(items.subList(0, MAX_PREVIEW_ITEMS));
        }
        eventPublisher.publishEvent(new FaqAuditEvent(
                tenantId,
                AuditAction.FAQ_DOC_IMPORT.name(),
                "faq:doc-preview",
                "file=" + safeName(filename) + ",strategy=" + mode + ",parsed=" + total,
                "system"));
        return new Preview(total, items);
    }

    /**
     * 确认入库：只接受前端回传（含人工修改）的问答对，全部落 DRAFT，走既有审核发布链路。
     */
    public ImportReport commit(long tenantId, List<DraftItem> items, String operator) {
        if (items == null || items.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "没有可入库的问答对");
        }
        if (items.size() > MAX_PREVIEW_ITEMS) {
            throw new BizException(ErrorCode.PARAM_INVALID, "单次最多入库 " + MAX_PREVIEW_ITEMS + " 条");
        }
        List<String> questions = new ArrayList<>(items.size());
        int created = 0;
        for (DraftItem item : items) {
            if (item == null || item.question() == null || item.question().isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "存在空问题");
            }
            if (item.answer() == null || item.answer().isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "问题「" + truncate(item.question()) + "」缺少答案");
            }
            faqService.create(
                    tenantId,
                    new FaqCommand(
                            truncate(item.question().trim()),
                            item.answer().trim(),
                            FaqDoc.AnswerType.TEXT,
                            null,
                            List.of(),
                            List.of(),
                            0,
                            false),
                    operator);
            created++;
            questions.add(truncate(item.question().trim()));
        }
        eventPublisher.publishEvent(new FaqAuditEvent(
                tenantId,
                AuditAction.FAQ_DOC_COMMIT.name(),
                "faq:doc-commit",
                "created=" + created,
                operator == null ? "admin" : operator));
        return new ImportReport(created, questions);
    }

    private List<DraftItem> byBlank(String content) {
        List<DraftItem> items = new ArrayList<>();
        for (String block : content.split("\\R{2,}")) {
            String trimmed = block.trim();
            if (!trimmed.isEmpty()) {
                items.add(fromSegment(trimmed));
            }
        }
        return items;
    }

    private List<DraftItem> byHeading(String content) {
        List<DraftItem> items = new ArrayList<>();
        String heading = null;
        StringBuilder body = new StringBuilder();
        for (String line : content.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.matches("^#{1,6}\\s+.*")) {
                if (heading != null && !body.toString().isBlank()) {
                    items.add(new DraftItem(
                            truncate(stripHeading(heading)), body.toString().trim(), heading));
                }
                heading = trimmed;
                body.setLength(0);
            } else if (!trimmed.isEmpty()) {
                body.append(trimmed).append('\n');
            }
        }
        if (heading != null && !body.toString().isBlank()) {
            items.add(new DraftItem(
                    truncate(stripHeading(heading)), body.toString().trim(), heading));
        }
        if (items.isEmpty()) {
            items.addAll(byBlank(content));
        }
        return items;
    }

    private List<DraftItem> byLength(String content, int maxChars) {
        List<DraftItem> items = new ArrayList<>();
        StringBuilder chunk = new StringBuilder();
        for (String block : content.split("\\R{2,}")) {
            String trimmed = block.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (chunk.length() > 0 && chunk.length() + trimmed.length() > maxChars) {
                items.add(fromSegment(chunk.toString()));
                chunk.setLength(0);
            }
            if (trimmed.length() > maxChars) {
                for (int start = 0; start < trimmed.length(); start += maxChars) {
                    String piece = trimmed.substring(start, Math.min(start + maxChars, trimmed.length()));
                    if (!piece.isBlank()) {
                        items.add(fromSegment(piece));
                    }
                }
                continue;
            }
            if (chunk.length() > 0) {
                chunk.append("\n\n");
            }
            chunk.append(trimmed);
        }
        if (chunk.length() > 0) {
            items.add(fromSegment(chunk.toString()));
        }
        return items;
    }

    private List<DraftItem> qaDirect(String content) {
        List<DraftItem> items = new ArrayList<>();
        for (String block : content.split("\\R{2,}")) {
            String question = null;
            String answer = null;
            for (String line : block.split("\\R")) {
                String trimmed = line.trim();
                if (trimmed.matches("^(Q|问)\\s*[:：].+")) {
                    question = trimmed.replaceFirst("^(Q|问)\\s*[:：]", "").trim();
                } else if (trimmed.matches("^(A|答)\\s*[:：].+")) {
                    answer = trimmed.replaceFirst("^(A|答)\\s*[:：]", "").trim();
                }
            }
            if (question != null && answer != null && !question.isBlank() && !answer.isBlank()) {
                items.add(new DraftItem(truncate(question), answer, "Q/A 直出"));
            }
        }
        if (items.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "未找到 Q:/A: 格式的问答对，请每行以 Q: 或 A: 开头并用空行分隔");
        }
        return items;
    }

    private DraftItem fromSegment(String segment) {
        QaPair pair = fallbackPair(segment);
        String hint = segment.length() <= 120 ? segment : segment.substring(0, 120);
        return new DraftItem(pair.question(), pair.answer(), hint);
    }

    private enum SplitStrategy {
        BY_BLANK,
        BY_HEADING,
        BY_LENGTH,
        QA_DIRECT;

        static SplitStrategy parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return BY_BLANK;
            }
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new BizException(ErrorCode.PARAM_INVALID, "strategy 只能是 BY_BLANK/BY_HEADING/BY_LENGTH/QA_DIRECT");
            }
        }
    }

    /** preview 的 total 是解析总数，items 最多截断到 {@link #MAX_PREVIEW_ITEMS} 条。 */
    public record Preview(int total, List<DraftItem> items) {}

    /**
     * @param source 命中片段，便于前端定位原文；人工编辑后可原样回传
     */
    public record DraftItem(String question, String answer, String source) {}

    private record QaPair(String question, String answer) {}
}
