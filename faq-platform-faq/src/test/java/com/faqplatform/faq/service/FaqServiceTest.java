package com.faqplatform.faq.service;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.tenant.TenantGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import javax.sql.DataSource;
import java.sql.Connection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * FAQ 维护服务：编辑不改状态、归一化去重、软删释放唯一键、租户配额。
 */
class FaqServiceTest {

    private JdbcTemplate jdbcTemplate;
    private FaqService faqService;

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:faq-service-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("schema-h2.sql"));
        }
        this.faqService = new FaqService(jdbcTemplate, event -> {
        }, null);
    }

    @Test
    void updateKeepsPublishedStatus() {
        Long id = faqService.create(1L, command("如何申请账号", "原答案", true), null);

        faqService.update(1L, id, command("如何申请账号", "改后答案", false));

        FaqDoc updated = faqService.require(1L, id);
        assertEquals(FaqDoc.Status.PUBLISHED, updated.status(), "编辑内容不得改变发布状态");
        assertEquals("改后答案", updated.answer());
    }

    @Test
    void updateIgnoresPublishFlagWhenAlreadyDraft() {
        Long id = faqService.create(1L, command("草稿问题", "答案", false), null);

        faqService.update(1L, id, command("草稿问题", "新答案", true));

        assertEquals(FaqDoc.Status.DRAFT, faqService.require(1L, id).status(),
                "发布必须走 publish 接口，编辑接口不得越权发布");
    }

    @Test
    void duplicateQuestionRejectedAfterNormalization() {
        faqService.create(1L, command("How Are You", "答案", true), null);

        BizException ex = assertThrows(BizException.class,
                () -> faqService.create(1L, command("ｈｏｗ　ａｒｅ　ｙｏｕ", "答案", true), null));

        assertEquals(ErrorCode.FAQ_CONFLICT, ex.errorCode(), "全角与多空白不应绕过重复校验");
    }

    @Test
    void deleteReleasesQuestionHash() {
        Long id = faqService.create(1L, command("如何重置密码", "答案", true), null);
        faqService.delete(1L, id);

        Long recreated = faqService.create(1L, command("如何重置密码", "新答案", true), null);

        assertEquals(1, faqService.countByTenant(1L));
        assertEquals("新答案", faqService.require(1L, recreated).answer());
    }

    @Test
    void quotaExceededRejected() {
        DataSource dataSource = jdbcTemplate.getDataSource();
        TenantGuard guard = tenantId -> new TenantGuard.TenantPolicy(tenantId, "demo", 1, 20);
        FaqService limited = new FaqService(new JdbcTemplate(dataSource), event -> {
        }, guard);

        limited.create(1L, command("第一个问题", "答案", true), null);

        BizException ex = assertThrows(BizException.class,
                () -> limited.create(1L, command("第二个问题", "答案", true), null));
        assertEquals(ErrorCode.TENANT_QUOTA_EXCEEDED, ex.errorCode());
    }

    private FaqCommand command(String question, String answer, boolean publish) {
        return new FaqCommand(question, answer, FaqDoc.AnswerType.TEXT, null,
                java.util.List.of(), java.util.List.of(), 0, publish);
    }
}
