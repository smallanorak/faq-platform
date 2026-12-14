package com.faqplatform.faq.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.core.web.PageResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * FAQ 维护服务：编辑不改状态、归一化去重、软删释放唯一键、租户配额、状态机、版本与回滚、导入。
 */
class FaqServiceTest {

    private JdbcTemplate jdbcTemplate;
    private FaqService faqService;
    private FaqImportExportService importExportService;
    private FaqCategoryService categoryService;
    private final List<Object> events = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:faq-service-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("schema-h2.sql"));
        }
        this.categoryService = new FaqCategoryService(jdbcTemplate, events::add);
        this.faqService = new FaqService(
                jdbcTemplate,
                events::add,
                null,
                new FaqVersionService(jdbcTemplate),
                categoryService,
                new ObjectMapper(),
                new FaqQueryService(jdbcTemplate));
        this.importExportService = new FaqImportExportService(faqService, null, events::add);
    }

    @Test
    void updateKeepsPublishedStatus() {
        Long id = faqService.create(1L, command("如何申请账号", "原答案", true), null);

        faqService.update(1L, id, command("如何申请账号", "改后答案", false), null);

        FaqDoc updated = faqService.require(1L, id);
        assertEquals(FaqDoc.Status.PUBLISHED, updated.status(), "编辑内容不得改变发布状态");
        assertEquals("改后答案", updated.answer());
    }

    @Test
    void updateIgnoresPublishFlagWhenAlreadyDraft() {
        Long id = faqService.create(1L, command("草稿问题", "答案", false), null);

        faqService.update(1L, id, command("草稿问题", "新答案", true), null);

        assertEquals(FaqDoc.Status.DRAFT, faqService.require(1L, id).status(), "发布必须走状态接口，编辑接口不得越权发布");
    }

    @Test
    void duplicateQuestionRejectedAfterNormalization() {
        faqService.create(1L, command("How Are You", "答案", true), null);

        BizException ex =
                assertThrows(BizException.class, () -> faqService.create(1L, command("ｈｏｗ　ａｒｅ　ｙｏｕ", "答案", true), null));

        assertEquals(ErrorCode.FAQ_CONFLICT, ex.errorCode(), "全角与多空白不应绕过重复校验");
    }

    @Test
    void deleteReleasesQuestionHash() {
        Long id = faqService.create(1L, command("如何重置密码", "答案", true), null);
        faqService.delete(1L, id, null);

        Long recreated = faqService.create(1L, command("如何重置密码", "新答案", true), null);

        assertEquals(1, faqService.countByTenant(1L));
        assertEquals("新答案", faqService.require(1L, recreated).answer());
    }

    @Test
    void quotaExceededRejected() {
        DataSource dataSource = jdbcTemplate.getDataSource();
        TenantGuard guard = tenantId -> new TenantGuard.TenantPolicy(tenantId, "demo", 1, 20);
        FaqService limited = new FaqService(
                new JdbcTemplate(dataSource),
                events::add,
                guard,
                new FaqVersionService(jdbcTemplate),
                categoryService,
                new ObjectMapper(),
                new FaqQueryService(jdbcTemplate));

        limited.create(1L, command("第一个问题", "答案", true), null);

        BizException ex =
                assertThrows(BizException.class, () -> limited.create(1L, command("第二个问题", "答案", true), null));
        assertEquals(ErrorCode.TENANT_QUOTA_EXCEEDED, ex.errorCode());
    }

    @Test
    void publishCreatesFirstVersionAndRejectsIllegalTransition() {
        Long id = faqService.create(1L, command("发布快照", "答案", false), null);

        faqService.transition(1L, id, FaqDoc.Status.PUBLISHED, "tester");

        List<FaqVersionService.VersionView> versions = faqService.versions(1L, id, 10);
        assertEquals(1, versions.size());
        assertEquals(1, versions.get(0).version(), "首个快照应为 v1，不出现空缺");

        BizException ex =
                assertThrows(BizException.class, () -> faqService.transition(1L, id, FaqDoc.Status.PENDING, "tester"));
        assertEquals(ErrorCode.FAQ_STATUS_INVALID, ex.errorCode());
    }

    @Test
    void rollbackRestoresSnapshotContent() {
        Long id = faqService.create(1L, command("回滚验证", "第一版答案", true), null);
        faqService.update(1L, id, command("回滚验证", "第二版答案", false), null);
        faqService.transition(1L, id, FaqDoc.Status.OFFLINE, "tester");
        faqService.transition(1L, id, FaqDoc.Status.PUBLISHED, "tester");
        assertEquals("第二版答案", faqService.require(1L, id).answer());

        faqService.rollback(1L, id, 1, "tester");

        FaqDoc restored = faqService.require(1L, id);
        assertEquals("第一版答案", restored.answer(), "回滚应恢复快照内容");
        assertEquals(FaqDoc.Status.PUBLISHED, restored.status());
        assertEquals(3, faqService.versions(1L, id, 10).size(), "回滚本身也产生一个新版本");
    }

    @Test
    void diffReportsChangedFields() {
        Long id = faqService.create(1L, command("差异验证", "版本一", true), null);
        faqService.update(1L, id, command("差异验证", "版本二", false), null);
        faqService.transition(1L, id, FaqDoc.Status.OFFLINE, null);
        faqService.transition(1L, id, FaqDoc.Status.PUBLISHED, null);

        List<FaqService.FieldDiff> diffs = faqService.diff(1L, id, 1, 2);

        assertTrue(diffs.stream()
                .anyMatch(
                        diff -> "answer".equals(diff.field()) && "版本一".equals(diff.from()) && "版本二".equals(diff.to())));
    }

    @Test
    void categoryMustExistAndCannotBeDeletedWhenInUse() {
        BizException missing =
                assertThrows(BizException.class, () -> faqService.create(1L, commandWithCategory("分类校验", 999L), null));
        assertEquals(ErrorCode.PARAM_INVALID, missing.errorCode());

        Long categoryId = categoryService.create(1L, null, "账号", 0, null);
        faqService.create(1L, commandWithCategory("带分类的问题", categoryId), null);

        BizException inUse = assertThrows(BizException.class, () -> categoryService.delete(1L, categoryId, null));
        assertTrue(inUse.getMessage().contains("不能删除"));
    }

    @Test
    void categoryLoopRejected() {
        Long root = categoryService.create(1L, null, "根", 0, null);
        Long child = categoryService.create(1L, root, "子", 0, null);

        assertThrows(BizException.class, () -> categoryService.update(1L, root, child, "根", 0, null));
    }

    @Test
    void importDryRunDoesNotPersistAndRealImportCreates() {
        String csv = "question,answer,answerType,tags,synonyms,weight,status\n"
                + "\"如何开发票\",\"在财务页面申请\",TEXT,\"财务|发票\",\"开票|发票怎么开\",10,DRAFT\n";

        FaqImportExportService.ImportReport dry = importExportService.importCsv(1L, csv, true, null);
        assertEquals(1, dry.created());
        assertTrue(dry.dryRun());
        assertEquals(0, faqService.countByTenant(1L), "预览模式不得落库");

        FaqImportExportService.ImportReport real = importExportService.importCsv(1L, csv, false, null);
        assertEquals(1, real.created());
        assertEquals(0, real.errors().size());
        assertEquals(1, faqService.countByTenant(1L));

        String exported = importExportService.export(1L);
        assertTrue(exported.contains("如何开发票"));
        assertTrue(exported.contains("开票"));
    }

    @Test
    void importReportsRowErrorWithoutAbortingOthers() {
        String csv = "question,answer,answerType,tags,synonyms,weight,status\n"
                + "\"正常问题\",\"答案\",TEXT,,,0,DRAFT\n"
                + "\"缺答案问题\",\"\",TEXT,,,0,DRAFT\n";

        FaqImportExportService.ImportReport report = importExportService.importCsv(1L, csv, false, null);

        assertEquals(1, report.created());
        assertEquals(1, report.errors().size());
        assertEquals(3, report.errors().get(0).line());
    }

    @Test
    void importTemplateLoadsCleanlyWithoutCreatingAnything() {
        String template = importExportService.importTemplate();
        assertTrue(template.startsWith("\uFEFF"), "带 BOM，Excel 打开不乱码");
        assertTrue(template.contains("question,answer,answerType,tags,synonyms,weight,status"), "表头与解析器一致：" + template);

        FaqImportExportService.ImportReport report = importExportService.importCsv(1L, template, false, null);
        assertEquals(0, report.total(), "模板只有 # 注释行，不算数据行");
        assertEquals(0, report.created());
        assertEquals(0, report.errors().size(), "模板本身不该产生行级错误：" + report.errors());
        assertEquals(0, importExportService.importCsv(1L, template, true, null).total());
    }

    @Test
    void importTxtCreatesFromQuestionAnswerLines() {
        String txt = importExportService.importTemplateTxt();
        assertTrue(txt.startsWith("\uFEFF"), "带 BOM，记事本打开不乱码");
        assertEquals(0, importExportService.importTxt(1L, txt, false, null).total(), "模板只有注释行");

        String lines = "# 说明\n\n如何退款|在订单详情页点申请退款|原路退回。\n没说竖线的问题\n";
        FaqImportExportService.ImportReport report = importExportService.importTxt(1L, lines, false, null);

        assertEquals(2, report.total(), "注释与空行不算数据行");
        assertEquals(1, report.created());
        assertEquals(1, report.errors().size());
        assertEquals(4, report.errors().get(0).line(), "行号按 TXT 原文回推，第 4 行缺答案");
        assertTrue(
                faqService.page(1L, null, 1, 20).records().stream().anyMatch(doc -> "如何退款".equals(doc.question())),
                "竖线只切第一个，答案里的竖线保留");
    }

    @Test
    void commentLinesAreSkippedButRealRowsStillImport() {
        String csv = "question,answer,answerType,tags,synonyms,weight,status\n"
                + "# 说明行，导入时忽略\n"
                + "\n"
                + "\"带注释文件的问题\",\"答案\",TEXT,,,0,DRAFT\n";

        FaqImportExportService.ImportReport report = importExportService.importCsv(1L, csv, false, null);
        assertEquals(1, report.total(), "注释与空行不计入 total");
        assertEquals(1, report.created());
        assertEquals(0, report.errors().size());
    }

    @Test
    void auditEventPublishedOnWrite() {
        Long id = faqService.create(1L, command("审计验证", "答案", true), null);
        faqService.update(1L, id, command("审计验证", "新答案", false), "ops");
        faqService.delete(1L, id, null);

        List<FaqAuditEvent> audits = events.stream()
                .filter(FaqAuditEvent.class::isInstance)
                .map(FaqAuditEvent.class::cast)
                .toList();
        assertFalse(audits.isEmpty());
        assertTrue(audits.stream().anyMatch(event -> "FAQ_UPDATE".equals(event.action())));
        assertTrue(audits.stream().anyMatch(event -> "FAQ_DELETE".equals(event.action())));
        assertTrue(audits.stream().allMatch(event -> Long.valueOf(1L).equals(event.tenantId())));
    }

    @Test
    void transitionToSameStatusIsIdempotent() {
        Long id = faqService.create(1L, command("幂等发布验证", "答案", true), null);
        int versionsBefore = faqService.versions(1L, id, 50).size();
        int eventsBefore = events.size();

        faqService.transition(1L, id, FaqDoc.Status.PUBLISHED, "ops");

        assertEquals(FaqDoc.Status.PUBLISHED, faqService.require(1L, id).status());
        assertEquals(versionsBefore, faqService.versions(1L, id, 50).size(), "重复发布不得生成新版本");
        assertEquals(eventsBefore, events.size(), "重复发布不得再发事件与审计");
    }

    @Test
    void categoryWritesAreAudited() {
        Long id = categoryService.create(1L, null, "审计分类", 0, "tester");
        categoryService.update(1L, id, null, "审计分类-改", 0, "tester");
        categoryService.delete(1L, id, "tester");

        List<String> actions = events.stream()
                .filter(FaqAuditEvent.class::isInstance)
                .map(FaqAuditEvent.class::cast)
                .filter(event -> event.target().startsWith("category:"))
                .map(FaqAuditEvent::action)
                .toList();
        assertTrue(actions.contains("CATEGORY_CREATE"));
        assertTrue(actions.contains("CATEGORY_UPDATE"));
        assertTrue(actions.contains("CATEGORY_DELETE"));
        assertTrue(events.stream()
                .filter(FaqAuditEvent.class::isInstance)
                .map(FaqAuditEvent.class::cast)
                .allMatch(event ->
                        "tester".equals(event.operator()) || !event.target().startsWith("category:")));
    }

    @Test
    void importFailsBeforeWritingWhenQuotaWouldBeExceeded() {
        TenantGuard tinyQuota = tenantId -> new TenantGuard.TenantPolicy(tenantId, "tiny", 2, 20);
        FaqImportExportService guarded = new FaqImportExportService(faqService, tinyQuota, events::add);

        String csv = "question,answer,answerType,tags,synonyms,weight,status\n"
                + "\"配额问题一\",\"答案\",TEXT,,,0,DRAFT\n"
                + "\"配额问题二\",\"答案\",TEXT,,,0,DRAFT\n"
                + "\"配额问题三\",\"答案\",TEXT,,,0,DRAFT\n";

        BizException ex = assertThrows(BizException.class, () -> guarded.importCsv(1L, csv, false, null));
        assertEquals(ErrorCode.TENANT_QUOTA_EXCEEDED, ex.errorCode());
        assertEquals(0, faqService.countByTenant(1L), "预检失败必须一条都不写");
    }

    @Test
    void importWithinQuotaStillWorks() {
        TenantGuard quota = tenantId -> new TenantGuard.TenantPolicy(tenantId, "ok", 10, 20);
        FaqImportExportService guarded = new FaqImportExportService(faqService, quota, events::add);

        String csv = "question,answer,answerType,tags,synonyms,weight,status\n" + "\"配额内问题\",\"答案\",TEXT,,,0,DRAFT\n";

        assertEquals(1, guarded.importCsv(1L, csv, false, null).created());
    }

    private FaqCommand command(String question, String answer, boolean publish) {
        return new FaqCommand(question, answer, FaqDoc.AnswerType.TEXT, null, List.of(), List.of(), 0, publish);
    }

    @Test
    void pageFiltersByKeywordAcrossQuestionAndAnswer() {
        faqService.create(1L, command("如何退款", "进入订单页申请退款", true), null);
        faqService.create(1L, command("发票怎么开", "在个人中心开电子发票", true), null);

        PageResult<FaqDoc> byQuestion = faqService.page(1L, null, "退款", null, 1, 20);
        PageResult<FaqDoc> byAnswer = faqService.page(1L, null, "电子发票", null, 1, 20);
        PageResult<FaqDoc> noMatch = faqService.page(1L, null, "不存在的词", null, 1, 20);

        assertEquals(1L, byQuestion.total());
        assertEquals("如何退款", byQuestion.records().get(0).question());
        assertEquals(1L, byAnswer.total(), "答案命中也要算");
        assertEquals(0L, noMatch.total());
    }

    @Test
    void pageEscapesLikeWildcards() {
        faqService.create(1L, command("折扣 100% 退款", "全额退", true), null);
        faqService.create(1L, command("折扣 1000 退款", "全额退", true), null);

        PageResult<FaqDoc> result = faqService.page(1L, null, "100%", null, 1, 20);
        PageResult<FaqDoc> underscore = faqService.page(1L, null, "折_扣", null, 1, 20);

        assertEquals(1L, result.total(), "% 必须按字面匹配，不能被当成通配符");
        assertEquals(0L, underscore.total(), "_ 同理，且中文之间本就没有单字符间隔");
    }

    @Test
    void pageFiltersByCategoryAndStatus() {
        faqService.create(1L, command("问题甲", "答案甲", true), null);

        assertEquals(0L, faqService.page(1L, null, null, 999_999L, 1, 20).total(), "不存在的分类不该命中任何记录");
        assertEquals(1L, faqService.page(1L, "PUBLISHED", null, null, 1, 20).total());
        assertEquals(0L, faqService.page(1L, "DRAFT", null, null, 1, 20).total());
    }

    private FaqCommand commandWithCategory(String question, Long categoryId) {
        return new FaqCommand(question, "答案", FaqDoc.AnswerType.TEXT, categoryId, List.of(), List.of(), 0, true);
    }

    @Test
    void pageFiltersByTagOnAnyPosition() {
        faqService.create(1L, tagCommand("唯一标签", List.of("财务")), null);
        faqService.create(1L, tagCommand("标签在中间", List.of("审计", "财务", "退款")), null);
        faqService.create(1L, tagCommand("标签在尾部", List.of("审计", "财务")), null);
        faqService.create(1L, tagCommand("无标签", List.of()), null);

        assertEquals(3L, faqService.page(1L, null, null, null, "财务", 1, 20).total(), "首/中/尾/唯一四种位置都要命中");
        assertEquals(0L, faqService.page(1L, null, null, null, "财", 1, 20).total(), "必须整标签匹配，不能命中「财务」的前缀");
        assertEquals(1L, faqService.page(1L, null, null, null, "退款", 1, 20).total());
    }

    @Test
    void tagCloudCountsPerTenant() {
        faqService.create(1L, tagCommand("标签一", List.of("财务", "审计")), null);
        faqService.create(1L, tagCommand("标签二", List.of("财务")), null);
        faqService.create(2L, tagCommand("别的租户", List.of("财务", "外部")), null);

        List<FaqService.TagCount> tags = faqService.tags(1L);

        assertEquals(List.of(new FaqService.TagCount("财务", 2), new FaqService.TagCount("审计", 1)), tags, "按次数倒序，且不串租户");
    }

    @Test
    void updateTagsRejectsIllegalInput() {
        Long id = faqService.create(1L, command("标签校验", "答案", true), null);

        BizException comma =
                assertThrows(BizException.class, () -> faqService.updateTags(1L, id, List.of("a,b"), "tester"));
        assertEquals(ErrorCode.PARAM_INVALID, comma.errorCode());

        BizException tooLong = assertThrows(
                BizException.class, () -> faqService.updateTags(1L, id, List.of("x".repeat(51)), "tester"));
        assertEquals(ErrorCode.PARAM_INVALID, tooLong.errorCode());

        faqService.updateTags(1L, id, List.of(" 财务 ", "", "财务", "审计"), "tester");
        assertEquals(List.of("财务", "审计"), faqService.require(1L, id).tags(), "清洗规则：trim、去空、去重保序");
    }

    private FaqCommand tagCommand(String question, List<String> tags) {
        return new FaqCommand(question, "答案", FaqDoc.AnswerType.TEXT, null, tags, List.of(), 0, true);
    }

    @Test
    void transitionRecordsSubmitterAndPublisher() {
        Long id = faqService.create(1L, command("留痕问题", "答案", false), "alice");

        faqService.transition(1L, id, FaqDoc.Status.PENDING, "alice");
        faqService.transition(1L, id, FaqDoc.Status.PUBLISHED, "bob");

        FaqService.StatusActors actors = faqService.statusActors(1L, id);
        assertEquals("alice", actors.submittedBy());
        assertEquals("bob", actors.publishedBy(), "提交人与发布人不是同一个人时必须能看出来");
        assertNotNull(actors.submittedAt());
        assertNotNull(actors.publishedAt());
    }

    @Test
    void createPublishedRecordsPublisher() {
        Long id = faqService.create(1L, command("建即发布", "答案", true), "carol");

        FaqService.StatusActors actors = faqService.statusActors(1L, id);

        assertEquals("carol", actors.publishedBy(), "建即发布也要留发布人，否则详情里会出现「已发布但没人发布过」");
        assertNull(actors.submittedBy());
        assertNotNull(actors.publishedAt());
    }

    @Test
    void rejectKeepsSubmitter() {
        Long id = faqService.create(1L, command("被驳回的", "答案", false), null);
        faqService.transition(1L, id, FaqDoc.Status.PENDING, "dave");
        faqService.transition(1L, id, FaqDoc.Status.DRAFT, "erin");

        FaqService.StatusActors actors = faqService.statusActors(1L, id);

        assertEquals("dave", actors.submittedBy(), "驳回回草稿不该抹掉「谁提交过」");
        assertNull(actors.publishedBy(), "从未发布过，发布人保持空");
    }

    @Test
    void rollbackRecordsPublisher() {
        Long id = faqService.create(1L, command("回滚留痕", "v1", true), "carol");
        faqService.update(1L, id, command("回滚留痕", "v2", false), "carol");
        faqService.transition(1L, id, FaqDoc.Status.OFFLINE, "carol");
        faqService.transition(1L, id, FaqDoc.Status.PUBLISHED, "carol");

        faqService.rollback(1L, id, 1, "frank");

        assertEquals("frank", faqService.statusActors(1L, id).publishedBy(), "回滚也是一次发布，发布人必须被改写");
    }
}
