package com.faqplatform.faq.service;

import com.faqplatform.core.audit.AuditAction;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.core.web.PageResult;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;

/**
 * FAQ 批量导入导出（CSV）。
 * <p>导入支持 dry-run 预览与逐行错误收集：单行失败不影响其他行；
 * 已存在的问题按内容更新（不改变发布状态），新问题落为草稿或按 status 列发布。</p>
 * <p><b>事务口径</b>：本方法不开整批事务，每行由 {@link FaqService} 的写方法独立提交。
 * 这样失败的行走错误清单、成功的行已在库里，报告与库永远一致。
 * 查重改为导入前一次批量预取（原 N 次查询压成 1 次），但写入仍是逐行——
 * 绕开 {@link FaqService} 自写批量插入会丢掉审计、事件与索引刷新，不值得。</p>
 * <p>CSV 约定：首行为表头，字段可用双引号包裹；tags / synonyms 内部用竖线分隔。</p>
 */
public class FaqImportExportService {

    private static final Logger log = LoggerFactory.getLogger(FaqImportExportService.class);

    private static final String HEADER = "question,answer,answerType,tags,synonyms,weight,status";

    private static final int MAX_ROWS = 5000;

    private final FaqService faqService;
    private final TenantGuard tenantGuard;
    private final ApplicationEventPublisher eventPublisher;

    public FaqImportExportService(
            FaqService faqService, TenantGuard tenantGuard, ApplicationEventPublisher eventPublisher) {
        this.faqService = faqService;
        this.tenantGuard = tenantGuard;
        this.eventPublisher = eventPublisher;
    }

    /** 导出全量 FAQ（不含已删除），带 UTF-8 BOM 便于 Excel 直接打开。 */
    public String export(Long tenantId) {
        StringBuilder builder = new StringBuilder("\uFEFF").append(HEADER).append('\n');
        int page = 1;
        int size = 200;
        while (true) {
            PageResult<FaqDoc> result = faqService.page(tenantId, null, page, size);
            for (FaqDoc doc : result.records()) {
                List<String> synonyms = faqService.synonymsOf(tenantId, doc.id());
                builder.append(csv(doc.question()))
                        .append(',')
                        .append(csv(doc.answer()))
                        .append(',')
                        .append(doc.answerType().name())
                        .append(',')
                        .append(csv(String.join("|", doc.tags())))
                        .append(',')
                        .append(csv(String.join("|", synonyms)))
                        .append(',')
                        .append(doc.weight())
                        .append(',')
                        .append(doc.status().name())
                        .append('\n');
            }
            if ((long) page * size >= result.total()) {
                break;
            }
            page++;
        }
        return builder.toString();
    }

    /**
     * 导入 CSV。
     * <p>写入前先做配额预检：仅统计「本文件里将新增的条数」，{@code 现有 + 将新增 > maxFaq} 直接拒绝，
     * 避免导到一半撞上限、留下半批数据。dry-run 不做写入也不预检配额。</p>
     *
     * @param dryRun true 时只校验与统计，不落库
     */
    public ImportReport importCsv(Long tenantId, String csvText, boolean dryRun, String operator) {
        List<String> lines = readLines(csvText);
        if (lines.isEmpty()) {
            throw new BizException(ErrorCode.IMPORT_FAILED, "文件为空或缺少表头");
        }
        List<String> rows = lines.subList(1, lines.size());
        if (rows.size() > MAX_ROWS) {
            throw new BizException(ErrorCode.IMPORT_FAILED, "单次导入不能超过 " + MAX_ROWS + " 行");
        }
        if (!dryRun) {
            preflightQuota(tenantId, rows);
        }

        int created = 0;
        int updated = 0;
        int skipped = 0;
        List<RowError> errors = new ArrayList<>();

        // 先把本批能解析出的问题收集起来，一次查出已存在的 id（把 N 次查重压成 1 次）
        Map<String, Long> known = faqService.idsByQuestion(tenantId, collectQuestions(rows));

        for (int i = 0; i < rows.size(); i++) {
            int lineNo = i + 2;
            String raw = rows.get(i);
            if (raw.isBlank()) {
                continue;
            }
            List<String> cells;
            try {
                cells = parseCsv(raw);
            } catch (RuntimeException ex) {
                errors.add(new RowError(lineNo, null, "CSV 格式错误：" + ex.getMessage()));
                continue;
            }
            if (cells.isEmpty()) {
                continue;
            }
            String question = cell(cells, 0);
            String answer = cell(cells, 1);
            if (question == null || question.isBlank()) {
                errors.add(new RowError(lineNo, null, "question 不能为空"));
                continue;
            }
            if (answer == null || answer.isBlank()) {
                errors.add(new RowError(lineNo, question, "answer 不能为空"));
                continue;
            }
            try {
                FaqDoc.AnswerType answerType = parseAnswerType(cell(cells, 2));
                List<String> tags = splitMulti(cell(cells, 3));
                List<String> synonyms = splitMulti(cell(cells, 4));
                int weight = parseWeight(cell(cells, 5));
                boolean publish = parsePublish(cell(cells, 6));
                FaqCommand command =
                        new FaqCommand(question, answer, answerType, null, tags, synonyms, weight, publish);

                Long existingId = known.get(question);
                if (existingId != null) {
                    if (dryRun) {
                        skipped++;
                    } else {
                        faqService.update(tenantId, existingId, command, operator);
                        updated++;
                    }
                } else if (dryRun) {
                    created++;
                } else {
                    // 记回 known：同一文件里重复出现的问题，第二次起走更新，避免撞唯一约束
                    known.put(question, faqService.create(tenantId, command, operator));
                    created++;
                }
            } catch (BizException ex) {
                errors.add(new RowError(lineNo, question, ex.getMessage()));
            } catch (RuntimeException ex) {
                log.warn("[tenant={}] 导入第 {} 行失败", tenantId, lineNo, ex);
                errors.add(
                        new RowError(lineNo, question, "处理失败：" + ex.getClass().getSimpleName()));
            }
        }

        if (!dryRun && created > 0) {
            log.info("[tenant={}] 导入完成：新增 {}，更新 {}，跳过 {}，错误 {}", tenantId, created, updated, skipped, errors.size());
        }
        if (!dryRun) {
            eventPublisher.publishEvent(new FaqAuditEvent(
                    tenantId,
                    AuditAction.FAQ_IMPORT.name(),
                    "import",
                    "total=" + rows.size() + ",created=" + created + ",updated=" + updated + ",errors=" + errors.size(),
                    operator == null ? "admin" : operator));
        }
        return new ImportReport(rows.size(), created, updated, skipped, dryRun, errors);
    }

    /**
     * 宽松解析每行第一列，只收集能拿到的问题文本用于批量查重；
     * 解析失败或问题为空的行走主循环里的原有错误分支，这里静默跳过。
     */
    private List<String> collectQuestions(List<String> rows) {
        List<String> questions = new ArrayList<>(rows.size());
        for (String raw : rows) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            List<String> cells;
            try {
                cells = parseCsv(raw);
            } catch (RuntimeException ex) {
                continue;
            }
            if (cells.isEmpty()) {
                continue;
            }
            String question = cell(cells, 0);
            if (question != null && !question.isBlank()) {
                questions.add(question);
            }
        }
        return questions;
    }

    /**
     * 写入前配额预检：同一文件内重复的问题只算一次；已存在（按问题文本匹配）的不占新增额度。
     * <p>只读，不改库。租户守卫缺失（未装配 tenant 模块）时跳过。</p>
     */
    private void preflightQuota(Long tenantId, List<String> rows) {
        if (tenantGuard == null) {
            return;
        }
        TenantGuard.TenantPolicy policy = tenantGuard.requireActive(tenantId);
        if (policy.maxFaq() <= 0) {
            return;
        }
        Set<String> seen = new HashSet<>();
        long willCreate = 0;
        for (String raw : rows) {
            if (raw.isBlank()) {
                continue;
            }
            List<String> cells;
            try {
                cells = parseCsv(raw);
            } catch (RuntimeException ex) {
                continue;
            }
            String question = cell(cells, 0);
            if (question == null || question.isBlank() || !seen.add(question.trim())) {
                continue;
            }
            if (faqService.findIdByQuestion(tenantId, question).isEmpty()) {
                willCreate++;
            }
        }
        long current = faqService.countByTenant(tenantId);
        if (current + willCreate > policy.maxFaq()) {
            throw new BizException(
                    ErrorCode.TENANT_QUOTA_EXCEEDED,
                    "本次将新增 " + willCreate + " 条，现有 " + current + " 条，超出租户上限 " + policy.maxFaq() + "；已取消导入，未写入任何数据");
        }
    }

    /** 把一段问题文本落为草稿，用于「反馈转 FAQ」。 */
    public Long draftFromQuestion(Long tenantId, String question, String operator) {
        String normalized = question == null ? "" : question.trim();
        if (normalized.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "问题不能为空");
        }
        return faqService.create(
                tenantId,
                new FaqCommand(normalized, "（待补充答案）", FaqDoc.AnswerType.TEXT, null, List.of(), List.of(), 0, false),
                operator);
    }

    private List<String> readLines(String text) {
        if (text == null) {
            return List.of();
        }
        String cleaned = text.startsWith("\uFEFF") ? text.substring(1) : text;
        List<String> lines = new ArrayList<>();
        for (String line : cleaned.split("\\r?\\n")) {
            if (!line.isBlank()) {
                lines.add(line);
            }
        }
        if (!lines.isEmpty() && lines.get(0).startsWith("question")) {
            return lines;
        }
        throw new BizException(ErrorCode.IMPORT_FAILED, "首行必须为表头：" + HEADER);
    }

    private String cell(List<String> cells, int index) {
        return index < cells.size() ? cells.get(index) : null;
    }

    private List<String> splitMulti(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split("\\|"))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .toList();
    }

    private FaqDoc.AnswerType parseAnswerType(String value) {
        if (value == null || value.isBlank()) {
            return FaqDoc.AnswerType.TEXT;
        }
        try {
            return FaqDoc.AnswerType.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new BizException(ErrorCode.IMPORT_FAILED, "answerType 仅支持 TEXT/MARKDOWN/LINK");
        }
    }

    private int parseWeight(String value) {
        if (value == null || value.isBlank()) {
            return 0;
        }
        try {
            int weight = Integer.parseInt(value.trim());
            if (weight < 0 || weight > 100) {
                throw new BizException(ErrorCode.IMPORT_FAILED, "weight 取值范围 0-100");
            }
            return weight;
        } catch (NumberFormatException ex) {
            throw new BizException(ErrorCode.IMPORT_FAILED, "weight 必须为整数");
        }
    }

    private boolean parsePublish(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String normalized = value.trim().toUpperCase();
        return "PUBLISHED".equals(normalized) || "TRUE".equals(normalized);
    }

    private String csv(String value) {
        if (value == null) {
            return "";
        }
        String escaped = value.replace("\"", "\"\"");
        return "\"" + escaped + "\"";
    }

    private List<String> parseCsv(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        current.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    current.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                cells.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        if (quoted) {
            throw new IllegalArgumentException("引号未闭合");
        }
        cells.add(current.toString());
        return cells;
    }

    /**
     * @param total   数据行数
     * @param created 新增条数
     * @param updated 更新条数
     * @param skipped 已存在但未变更的条数
     * @param dryRun  是否预览模式
     * @param errors  逐行错误
     */
    public record ImportReport(
            int total, int created, int updated, int skipped, boolean dryRun, List<RowError> errors) {}

    /**
     * @param line     行号（从 2 开始，1 为表头）
     * @param question 该行问题，解析失败时为空
     * @param message  错误原因
     */
    public record RowError(int line, String question, String message) {}
}
