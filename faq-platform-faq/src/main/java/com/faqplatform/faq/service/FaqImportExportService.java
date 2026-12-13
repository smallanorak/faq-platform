package com.faqplatform.faq.service;

import com.faqplatform.core.audit.AuditAction;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.core.text.Csv;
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

    /**
     * 导入模板：表头、填写说明与解析器同源，前端下载的模板一定和解析规则对得上。
     * <p>说明行全部以 # 开头，导入时整行跳过，所以模板原样上传得到 0 条，不会凭空写入示例问答。</p>
     */
    public String importTemplate() {
        StringBuilder builder = new StringBuilder(Csv.BOM).append(HEADER).append('\n');
        builder.append(Csv.comment("每行一条问答；question 与 answer 必填，answerType 取 TEXT/MARKDOWN/LINK，留空按 TEXT"))
                .append('\n');
        builder.append(Csv.comment("tags、synonyms 内部用竖线 | 分隔；weight 取 0-100；status 填 PUBLISHED 直接发布，留空存为草稿"))
                .append('\n');
        builder.append(Csv.comment("以 # 开头的行和空行会被忽略；同一 question 已存在时按内容更新，不影响其它条目的状态"))
                .append('\n');
        builder.append(Csv.comment("示例（去掉行首的 # 即可使用）：")).append('\n');
        builder.append(Csv.comment(Csv.line(
                        "怎么创建销售订单", "在「销售」→「订单」里点新建，选客户和商品后保存即可。", "TEXT", "销售|订单", "如何新建销售订单|开单流程", "10", "")))
                .append('\n');
        return builder.toString();
    }

    /**
     * 导入模板（TXT）：每行一条问答，写成「问题|答案」。
     *
     * <p>给习惯用记事本维护问答的租户；只带问题与答案两列，标签、同义词、权重、
     * 直接发布这些能力仍然走 CSV 模板，避免两份格式各自演进。</p>
     */
    public String importTemplateTxt() {
        StringBuilder builder = new StringBuilder(Csv.BOM);
        builder.append("# 每行一条问答，格式：问题|答案\n");
        builder.append("# 竖线只切第一个，答案里出现竖线不受影响；答案里的换行请改成空格\n");
        builder.append("# 以 # 开头的行和空行会被忽略；用这个格式导入的条目不写标签，默认存为草稿\n");
        builder.append("# 需要标签、同义词、权重或直接发布，请下载 CSV 模板\n");
        builder.append("# 示例（去掉行首 # 即可使用）：\n");
        builder.append("# 怎么创建销售订单|在「销售」→「订单」里点新建，选客户和商品后保存即可。\n");
        return builder.toString();
    }

    /**
     * 导入 TXT：每行「问题|答案」，竖线只切第一个，答案里再出现竖线原样保留。
     *
     * <p>不给 TXT 开口子支持标签与同义词：两套格式各写一份解析，迟早对不上；
     * 需要这些字段就用 CSV。行号直接取 TXT 原文件行号，注释和空行不占号。</p>
     */
    public ImportReport importTxt(Long tenantId, String text, boolean dryRun, String operator) {
        String cleaned = text == null ? "" : (text.startsWith(Csv.BOM) ? text.substring(1) : text);
        if (cleaned.isBlank()) {
            throw new BizException(ErrorCode.IMPORT_FAILED, "文件为空");
        }
        List<String> rows = new ArrayList<>();
        List<Integer> lineNos = new ArrayList<>();
        String[] lines = cleaned.split("\\r?\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (Csv.ignorable(lines[i])) {
                continue;
            }
            String line = lines[i].trim();
            int separator = line.indexOf('|');
            String question = separator < 0 ? line : line.substring(0, separator).trim();
            String answer = separator < 0 ? "" : line.substring(separator + 1).trim();
            rows.add(Csv.line(question, answer));
            lineNos.add(i + 1);
        }
        int total = rows.size();
        if (total > MAX_ROWS) {
            throw new BizException(ErrorCode.IMPORT_FAILED, "单次导入不能超过 " + MAX_ROWS + " 行");
        }
        if (!dryRun) {
            preflightQuota(tenantId, rows);
        }
        Map<String, Long> known = faqService.idsByQuestion(tenantId, collectQuestions(rows));
        int created = 0;
        int updated = 0;
        int skipped = 0;
        List<RowError> errors = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            switch (applyRow(
                    tenantId, known, lineNos.get(i), Csv.parse(rows.get(i)), dryRun, operator, errors)) {
                case CREATED -> created++;
                case UPDATED -> updated++;
                case SKIPPED -> skipped++;
                default -> {}
            }
        }
        if (!dryRun) {
            eventPublisher.publishEvent(new FaqAuditEvent(
                    tenantId,
                    AuditAction.FAQ_IMPORT.name(),
                    "import-txt",
                    "total=" + total + ",created=" + created + ",updated=" + updated + ",errors=" + errors.size(),
                    operator == null ? "admin" : operator));
        }
        return new ImportReport(total, created, updated, skipped, dryRun, errors);
    }

    /** 导出全量 FAQ（不含已删除），带 UTF-8 BOM 便于 Excel 直接打开。 */
    public String export(Long tenantId) {
        StringBuilder builder = new StringBuilder(Csv.BOM).append(HEADER).append('\n');
        int page = 1;
        int size = 200;
        while (true) {
            PageResult<FaqDoc> result = faqService.page(tenantId, null, page, size);
            for (FaqDoc doc : result.records()) {
                List<String> synonyms = faqService.synonymsOf(tenantId, doc.id());
                builder.append(Csv.guard(doc.question()))
                        .append(',')
                        .append(Csv.guard(doc.answer()))
                        .append(',')
                        .append(doc.answerType().name())
                        .append(',')
                        .append(Csv.guard(String.join("|", doc.tags())))
                        .append(',')
                        .append(Csv.guard(String.join("|", synonyms)))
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
        // 模板里的说明行以 # 开头，不计入数据行数，也不参与配额与查重
        int total = (int) rows.stream().filter(row -> !Csv.ignorable(row)).count();
        if (total > MAX_ROWS) {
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
            if (Csv.ignorable(raw)) {
                continue;
            }
            List<String> cells;
            try {
                cells = Csv.parse(raw);
            } catch (RuntimeException ex) {
                errors.add(new RowError(lineNo, null, "CSV 格式错误：" + ex.getMessage()));
                continue;
            }
            switch (applyRow(tenantId, known, lineNo, cells, dryRun, operator, errors)) {
                case CREATED -> created++;
                case UPDATED -> updated++;
                case SKIPPED -> skipped++;
                default -> {}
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
                    "total=" + total + ",created=" + created + ",updated=" + updated + ",errors=" + errors.size(),
                    operator == null ? "admin" : operator));
        }
        return new ImportReport(total, created, updated, skipped, dryRun, errors);
    }

    /**
     * 单行落库：校验列、生成命令、按问题文本决定新增还是更新。
     * <p>CSV 与 TXT 两种入口都走这里，保证「同一问题按内容更新、单行失败不影响其他行」的口径一致。</p>
     */
    private RowOutcome applyRow(
            Long tenantId,
            Map<String, Long> known,
            int lineNo,
            List<String> cells,
            boolean dryRun,
            String operator,
            List<RowError> errors) {
        if (cells == null || cells.isEmpty()) {
            return RowOutcome.NONE;
        }
        String question = cell(cells, 0);
        String answer = cell(cells, 1);
        if (question == null || question.isBlank()) {
            errors.add(new RowError(lineNo, null, "question 不能为空"));
            return RowOutcome.NONE;
        }
        if (answer == null || answer.isBlank()) {
            errors.add(new RowError(lineNo, question, "answer 不能为空"));
            return RowOutcome.NONE;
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
                    return RowOutcome.SKIPPED;
                }
                faqService.update(tenantId, existingId, command, operator);
                return RowOutcome.UPDATED;
            }
            if (dryRun) {
                return RowOutcome.CREATED;
            }
            // 记回 known：同一文件里重复出现的问题，第二次起走更新，避免撞唯一约束
            known.put(question, faqService.create(tenantId, command, operator));
            return RowOutcome.CREATED;
        } catch (BizException ex) {
            errors.add(new RowError(lineNo, question, ex.getMessage()));
        } catch (RuntimeException ex) {
            log.warn("[tenant={}] 导入第 {} 行失败", tenantId, lineNo, ex);
            errors.add(new RowError(lineNo, question, "处理失败：" + ex.getClass().getSimpleName()));
        }
        return RowOutcome.NONE;
    }

    /** @param NONE 该行有错误或为空，已写入 errors */
    private enum RowOutcome {
        NONE,
        CREATED,
        UPDATED,
        SKIPPED
    }

    /**
     * 宽松解析每行第一列，只收集能拿到的问题文本用于批量查重；
     * 解析失败或问题为空的行走主循环里的原有错误分支，这里静默跳过。
     */
    private List<String> collectQuestions(List<String> rows) {
        List<String> questions = new ArrayList<>(rows.size());
        for (String raw : rows) {
            if (Csv.ignorable(raw)) {
                continue;
            }
            List<String> cells;
            try {
                cells = Csv.parse(raw);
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
            if (Csv.ignorable(raw)) {
                continue;
            }
            List<String> cells;
            try {
                cells = Csv.parse(raw);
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
        String cleaned = text.startsWith(Csv.BOM) ? text.substring(1) : text;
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
