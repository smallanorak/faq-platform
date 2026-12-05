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

    private static final String DOC_QA_PROMPT =
            "你是 FAQ 整理助手。请根据下面这段资料提炼出最常见的一个问题和对应的标准答案，"
                    + "严格按两行输出，第一行 Q: 问题，第二行 A: 答案，不要输出其他内容。";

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
        LlmPlugin llm = llmPlugin();
        if (llm != null) {
            try {
                LlmCompletion completion = llm.complete(
                        new LlmRequest(DOC_QA_PROMPT, tenantId, segment, List.of(), List.of(), 512), null);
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

    private LlmPlugin llmPlugin() {
        PluginRegistry registry = registryProvider.getIfAvailable();
        if (registry == null) {
            return null;
        }
        try {
            return registry.llm().orElse(null);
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

    private record QaPair(String question, String answer) {}
}
