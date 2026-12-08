package com.faqplatform.faq.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 场景话术：租户隔离、同场景唯一启用、兜底话术读取与缓存失效。
 */
class TenantPhraseServiceTest {

    private JdbcTemplate jdbcTemplate;
    private TenantPhraseService service;
    private final List<Object> events = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:faq-phrase-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("schema-h2.sql"));
        }
        // TTL=0：测试里不缓存，断言直接反映数据库
        this.service = new TenantPhraseService(jdbcTemplate, events::add, 0);
    }

    @Test
    void createAndListIsTenantScoped() {
        long id1 = service.create(1L, cmd("GREETING", "欢迎语", "您好，请问有什么可以帮您？", true), "tester");
        service.create(2L, cmd("GREETING", "别家欢迎语", "这是租户 2 的话术", true), "tester");

        List<TenantPhraseService.PhraseView> tenant1 = service.list(1L);
        assertEquals(1, tenant1.size());
        assertEquals(id1, tenant1.get(0).id());
        assertEquals("您好，请问有什么可以帮您？", tenant1.get(0).content());

        assertEquals(1, service.list(2L).size());
        assertTrue(service.list(3L).isEmpty(), "不存在的租户没有任何话术");
    }

    @Test
    void secondEnabledPhraseInSameSceneIsRejected() {
        service.create(1L, cmd("FALLBACK", null, "第一条兜底", true), "tester");
        BizException ex = assertThrows(
                BizException.class, () -> service.create(1L, cmd("FALLBACK", null, "第二条兜底", true), "tester"));
        assertTrue(ex.getMessage().contains("已有启用中的话术"));

        // 停用后可以再启用一条
        long first = service.list(1L).get(0).id();
        service.setEnabled(1L, first, false, "tester");
        long second = service.create(1L, cmd("FALLBACK", null, "第二条兜底", true), "tester");
        assertEquals("第二条兜底", service.resolveFallback(1L));
        assertEquals(2, service.list(1L).size());
        assertEquals(second, service.list(1L).get(1).id());
    }

    @Test
    void resolveFallbackOnlyReturnsEnabledPhrase() {
        assertNull(service.resolveFallback(1L), "没配置时应返回 null，由 Pipeline 回落全局话术");

        long id = service.create(1L, cmd("FALLBACK", null, "请联系人工客服 400-000-0000", true), "tester");
        assertEquals("请联系人工客服 400-000-0000", service.resolveFallback(1L));
        assertNull(service.resolveFallback(2L), "别的租户不能拿到这条");

        service.setEnabled(1L, id, false, "tester");
        assertNull(service.resolveFallback(1L), "停用后不再作为兜底");
    }

    @Test
    void cacheIsInvalidatedOnWrite() {
        TenantPhraseService cached = new TenantPhraseService(jdbcTemplate, events::add, 60_000L);
        assertNull(cached.resolveFallback(1L));

        long id = cached.create(1L, cmd("FALLBACK", null, "缓存后的兜底", true), "tester");
        assertEquals("缓存后的兜底", cached.resolveFallback(1L), "写操作清缓存，应立即读到");

        cached.setEnabled(1L, id, false, "tester");
        assertNull(cached.resolveFallback(1L), "停用同样清缓存");
    }

    @Test
    void invalidSceneOrBlankContentIsRejected() {
        assertThrows(BizException.class, () -> service.create(1L, cmd("NOT_A_SCENE", null, "内容", true), "tester"));
        assertThrows(BizException.class, () -> service.create(1L, cmd("GREETING", null, "   ", true), "tester"));
        assertThrows(
                BizException.class, () -> service.create(1L, cmd("GREETING", null, "x".repeat(2001), true), "tester"));
    }

    @Test
    void deleteIsSoftAndAudited() {
        long id = service.create(1L, cmd("CLOSING", "结束语", "感谢咨询，再见", true), "tester");
        service.delete(1L, id, "tester");

        assertTrue(service.list(1L).isEmpty(), "软删后不出现在列表");
        assertThrows(BizException.class, () -> service.require(1L, id), "直接取也取不到");
        long alive = jdbcTemplate.queryForObject(
                "SELECT COUNT(1) FROM tenant_phrase WHERE id = ? AND deleted = 1", Long.class, id);
        assertEquals(1L, alive, "行还在，只是标记 deleted");

        List<String> actions = events.stream()
                .filter(e -> e instanceof FaqAuditEvent)
                .map(e -> ((FaqAuditEvent) e).action())
                .toList();
        assertTrue(actions.contains("PHRASE_CREATE"), "新建要留审计：" + actions);
        assertTrue(actions.contains("PHRASE_DELETE"), "删除要留审计：" + actions);
    }

    @Test
    void applyTemplatesFillsAllEmptyScenes() {
        assertEquals(TenantPhraseService.SCENES.size(), TenantPhraseService.defaultTemplates().size(), "每个场景各一条模板");

        TenantPhraseService.ApplyResult result = service.applyTemplates(1L, "tester");
        assertEquals(TenantPhraseService.SCENES.size(), result.created());
        assertTrue(result.skippedScenes().isEmpty(), "空租户不该有跳过：" + result.skippedScenes());

        List<TenantPhraseService.PhraseView> rows = service.list(1L);
        assertEquals(TenantPhraseService.SCENES.size(), rows.size());
        assertTrue(rows.stream().allMatch(TenantPhraseService.PhraseView::enabled), "模板创建即启用");
        assertEquals(TenantPhraseService.defaultTemplates().get(1).content(), service.resolveFallback(1L), "套用后兜底立刻生效");

        // 幂等：再点一次不新增
        TenantPhraseService.ApplyResult again = service.applyTemplates(1L, "tester");
        assertEquals(0, again.created());
        assertEquals(TenantPhraseService.SCENES.size(), again.skippedScenes().size());
        assertEquals(TenantPhraseService.SCENES.size(), service.list(1L).size());

        assertTrue(service.list(2L).isEmpty(), "套用只影响本租户");
    }

    @Test
    void applyTemplatesSkipsSceneWithExistingRecordEvenIfDisabled() {
        long existing = service.create(1L, cmd("FALLBACK", "自建兜底", "我们自己写的兜底", false), "tester");

        TenantPhraseService.ApplyResult result = service.applyTemplates(1L, "tester");
        assertEquals(TenantPhraseService.SCENES.size() - 1, result.created());
        assertEquals(List.of("FALLBACK"), result.skippedScenes(), "已有记录的场景（哪怕停用）不覆盖");
        assertEquals("我们自己写的兜底", service.require(1L, existing).content(), "原内容未被改写");

        List<String> actions = events.stream()
                .filter(e -> e instanceof FaqAuditEvent)
                .map(e -> ((FaqAuditEvent) e).action())
                .toList();
        assertTrue(actions.contains("PHRASE_TEMPLATE_APPLY"), "套用要留汇总审计：" + actions);
    }

    private TenantPhraseService.PhraseCommand cmd(String scene, String title, String content, boolean enabled) {
        return new TenantPhraseService.PhraseCommand(scene, title, content, 0, enabled, null);
    }
}
