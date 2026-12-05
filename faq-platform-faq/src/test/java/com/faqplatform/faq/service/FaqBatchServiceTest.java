package com.faqplatform.faq.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 批量状态流转与批量打标签：部分成功语义、失败不牵连、标签合并与上限。
 */
class FaqBatchServiceTest {

    private JdbcTemplate jdbcTemplate;
    private FaqService faqService;
    private FaqBatchService batchService;
    private final List<Object> events = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:faq-batch-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("schema-h2.sql"));
        }
        this.faqService = new FaqService(
                jdbcTemplate,
                events::add,
                null,
                new FaqVersionService(jdbcTemplate),
                new FaqCategoryService(jdbcTemplate, events::add),
                new ObjectMapper(),
                new FaqQueryService(jdbcTemplate));
        this.batchService = new FaqBatchService(faqService, events::add);
    }

    @Test
    void batchPublishAllDrafts() {
        Long a = faqService.create(1L, command("批量问题甲", false), "tester");
        Long b = faqService.create(1L, command("批量问题乙", false), "tester");
        Long c = faqService.create(1L, command("批量问题丙", false), "tester");

        FaqBatchService.BatchResult result =
                batchService.changeStatus(1L, List.of(a, b, c), FaqDoc.Status.PUBLISHED, "ops");

        assertEquals(3, result.succeeded());
        assertTrue(result.failed().isEmpty());
        assertEquals(FaqDoc.Status.PUBLISHED, faqService.require(1L, a).status());
        assertEquals(FaqDoc.Status.PUBLISHED, faqService.require(1L, c).status());
        assertEquals(1, faqService.versions(1L, b, 10).size(), "每条都应生成自己的发布快照");

        List<String> actions = auditActions();
        assertEquals(3, actions.stream().filter("FAQ_PUBLISH"::equals).count(), "逐条都要有明细审计");
        assertEquals(1, actions.stream().filter("FAQ_BATCH_STATUS"::equals).count(), "另有一条批量汇总审计");
    }

    @Test
    void batchKeepsSucceededItemsWhenOneFails() {
        Long a = faqService.create(1L, command("部分成功甲", true), "tester");
        Long b = faqService.create(1L, command("部分成功乙", true), "tester");

        // b 已发布，再发布是幂等成功；这里用一个不存在的 id 制造失败
        FaqBatchService.BatchResult result =
                batchService.changeStatus(1L, List.of(a, 999_999L), FaqDoc.Status.OFFLINE, "ops");

        assertEquals(2, result.total());
        assertEquals(1, result.succeeded());
        assertEquals(1, result.failed().size());
        assertEquals(999_999L, result.failed().get(0).id());
        assertEquals(FaqDoc.Status.OFFLINE, faqService.require(1L, a).status(), "一条失败不得回滚已成功的条目");
        assertEquals(FaqDoc.Status.PUBLISHED, faqService.require(1L, b).status(), "未被选中的条目不应变化");
    }

    @Test
    void batchRejectsIllegalTransitionPerItem() {
        Long draft = faqService.create(1L, command("草稿不能直接下线", false), "tester");

        FaqBatchService.BatchResult result =
                batchService.changeStatus(1L, List.of(draft), FaqDoc.Status.OFFLINE, "ops");

        assertEquals(0, result.succeeded());
        assertEquals(1, result.failed().size());
        assertTrue(
                result.failed().get(0).message().contains("不允许"),
                "失败原因要能直接给运营看：" + result.failed().get(0).message());
        assertEquals(FaqDoc.Status.DRAFT, faqService.require(1L, draft).status());
    }

    @Test
    void tagAddRemoveReplace() {
        Long id = faqService.create(1L, commandWithTags("标签问题", List.of("财务")), "tester");

        batchService.tag(1L, List.of(id), List.of("退款", "财务"), FaqBatchService.TagMode.ADD, "ops");
        assertEquals(List.of("财务", "退款"), faqService.require(1L, id).tags(), "ADD 去重且保序");

        batchService.tag(1L, List.of(id), List.of("财务"), FaqBatchService.TagMode.REMOVE, "ops");
        assertEquals(List.of("退款"), faqService.require(1L, id).tags());

        batchService.tag(1L, List.of(id), List.of("账号", "权限"), FaqBatchService.TagMode.REPLACE, "ops");
        assertEquals(List.of("账号", "权限"), faqService.require(1L, id).tags(), "REPLACE 整体覆盖");

        batchService.tag(1L, List.of(id), List.of(), FaqBatchService.TagMode.REPLACE, "ops");
        assertTrue(faqService.require(1L, id).tags().isEmpty(), "REPLACE 传空表示清空标签");
    }

    @Test
    void tagUnchangedItemSkipsWrite() {
        Long id = faqService.create(1L, commandWithTags("已有标签", List.of("财务")), "tester");
        events.clear();

        batchService.tag(1L, List.of(id), List.of("财务"), FaqBatchService.TagMode.ADD, "ops");

        assertTrue(auditActions().stream().noneMatch("FAQ_TAG_UPDATE"::equals), "标签没变化时不应产生逐条审计");
        assertTrue(auditActions().stream().anyMatch("FAQ_BATCH_TAG"::equals), "汇总审计仍要留一条");
    }

    @Test
    void tagRejectsOversizeAndIllegalInput() {
        Long id = faqService.create(1L, command("标签校验", true), "tester");

        BizException tooMany = assertThrows(
                BizException.class,
                () -> batchService.tag(
                        1L,
                        List.of(id),
                        LongStream.range(0, 21).mapToObj(i -> "t" + i).toList(),
                        FaqBatchService.TagMode.ADD,
                        "ops"));
        assertEquals(ErrorCode.PARAM_INVALID, tooMany.errorCode());

        BizException comma = assertThrows(
                BizException.class,
                () -> batchService.tag(1L, List.of(id), List.of("a,b"), FaqBatchService.TagMode.ADD, "ops"));
        assertEquals(ErrorCode.PARAM_INVALID, comma.errorCode());

        BizException blankDiff = assertThrows(
                BizException.class,
                () -> batchService.tag(1L, List.of(id), List.of(), FaqBatchService.TagMode.ADD, "ops"));
        assertEquals(ErrorCode.PARAM_INVALID, blankDiff.errorCode(), "ADD 模式下空标签应直接拒绝");
    }

    @Test
    void batchLimitAndEmptyIds() {
        BizException empty = assertThrows(
                BizException.class, () -> batchService.changeStatus(1L, List.of(), FaqDoc.Status.PUBLISHED, "ops"));
        assertEquals(ErrorCode.PARAM_INVALID, empty.errorCode());

        List<Long> tooMany =
                LongStream.range(0, FaqBatchService.MAX_BATCH + 1).boxed().toList();
        BizException oversize = assertThrows(
                BizException.class, () -> batchService.changeStatus(1L, tooMany, FaqDoc.Status.PUBLISHED, "ops"));
        assertEquals(ErrorCode.PARAM_INVALID, oversize.errorCode());
    }

    @Test
    void duplicateIdsProcessedOnce() {
        Long id = faqService.create(1L, command("重复 id", false), "tester");

        FaqBatchService.BatchResult result =
                batchService.changeStatus(1L, List.of(id, id, id), FaqDoc.Status.PUBLISHED, "ops");

        assertEquals(1, result.total(), "重复 id 去重后只处理一次");
        assertEquals(1, result.succeeded());
    }

    private List<String> auditActions() {
        return events.stream()
                .filter(FaqAuditEvent.class::isInstance)
                .map(FaqAuditEvent.class::cast)
                .map(FaqAuditEvent::action)
                .toList();
    }

    private FaqCommand command(String question, boolean publish) {
        return new FaqCommand(question, "答案", FaqDoc.AnswerType.TEXT, null, List.of(), List.of(), 0, publish);
    }

    private FaqCommand commandWithTags(String question, List<String> tags) {
        return new FaqCommand(question, "答案", FaqDoc.AnswerType.TEXT, null, tags, List.of(), 0, false);
    }
}
