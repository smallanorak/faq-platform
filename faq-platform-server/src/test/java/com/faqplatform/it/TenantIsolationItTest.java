package com.faqplatform.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.account.service.SessionService;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.faq.service.FaqCommand;
import com.faqplatform.faq.service.FaqService;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

/**
 * 链路三：租户隔离。
 *
 * <p>三层验证：</p>
 * <ol>
 *   <li>行为层：B 租户拿不到 A 租户的数据。</li>
 *   <li>清单层：从 information_schema 自动发现所有带 tenant_id 的表，新表未登记直接失败。</li>
 *   <li>契约层：扫描真实下发的 SELECT/INSERT/UPDATE/DELETE，租户表必须带 tenant_id 过滤或列。</li>
 * </ol>
 *
 * <p>表清单不再靠手工常量维护，避免新增计费/账号表后契约仍只覆盖旧的 12 张表。</p>
 */
@EnabledIf("com.faqplatform.it.ItDatabase#available")
class TenantIsolationItTest extends MySqlItBase {

    /**
     * 已审阅的租户表登记清单。数据库里出现带 tenant_id 的新表而未登记时，清单用例失败，
     * 强制作者确认该表是否需要纳入租户隔离契约。
     */
    private static final Set<String> REGISTERED_TENANT_TABLES = Set.of(
            "admin_token",
            "audit_log",
            "bill",
            "bill_refund",
            "billing_account",
            "billing_meter_backfill",
            "billing_meter_daily",
            "billing_meter_event",
            "billing_notice",
            "billing_reservation",
            "faq_category",
            "faq_chitchat",
            "faq_feedback",
            "faq_item",
            "faq_related",
            "faq_synonym",
            "faq_version",
            "ledger_entry",
            "payment_order",
            "payment_refund",
            "qa_call_log",
            "qa_session_turn",
            "qa_stat_daily",
            "sensitive_word",
            "sensitive_word_import",
            "subscription",
            "tenant_app",
            "tenant_app_ip_rule",
            "tenant_model_config",
            "tenant_model_probe_log",
            "tenant_phrase",
            "tenant_webhook",
            "user_session",
            "user_tenant",
            "webhook_delivery");

    /**
     * 显式白名单：每条都要写清为什么允许跨租户。白名单超过 5 条说明隔离在退化。
     * 认证表按全局令牌摘要查找，找到后才建立租户上下文，不是业务数据跨租户读取。
     */
    private static final List<TenantSqlContract.Allowed> ALLOWED = List.of(
            new TenantSqlContract.Allowed(
                    Pattern.compile("(?i)FROM\\s+(?:ADMIN_TOKEN|USER_SESSION)\\b.*\\bWHERE\\b.*\\bTOKEN_HASH\\b"),
                    "认证表按全局令牌/会话摘要查找，查到后才建立租户上下文"),
            new TenantSqlContract.Allowed(
                    Pattern.compile("(?i)FROM\\s+TENANT_APP\\b"), "平台端应用治理：app_id 全局唯一，平台管理员本就跨租户"),
            new TenantSqlContract.Allowed(
                    Pattern.compile("(?i)FROM\\s+WEBHOOK_DELIVERY\\s+D\\s+JOIN\\s+TENANT_WEBHOOK\\s+H"),
                    "投递调度全局扫描到期记录，逐条按记录内的 tenant_id 使用，不向调用方暴露"),
            new TenantSqlContract.Allowed(
                    Pattern.compile("(?i)FROM\\s+PAYMENT_REFUND\\b.*\\bWHERE\\b.*\\bSTATUS\\s*=\\s*\\?"),
                    "平台退款运营按状态跨租户扫描异常退款，仅平台令牌可达，不向租户暴露"));

    @Autowired
    private FaqService faqService;

    @Autowired
    private SessionService sessionService;

    private String consoleSession;

    @BeforeEach
    void openConsoleSession() {
        consoleSession = sessionService.create(TENANT_A + 100_000, TENANT_A, "127.0.0.1", "it-test");
    }

    @Test
    void tenantTablesAreDiscoveredAndRegistered() {
        Set<String> actual = discoverTenantTables();
        Set<String> expected = new TreeSet<>(REGISTERED_TENANT_TABLES);
        assertTrue(actual.size() >= 12, "至少应发现既有 12 张租户表，实际：" + actual);

        Set<String> missing = new TreeSet<>(actual);
        missing.removeAll(expected);
        assertTrue(missing.isEmpty(), "以下表带 tenant_id 但未登记，请确认隔离策略并加入 REGISTERED_TENANT_TABLES：\n" + missing);

        Set<String> stale = new TreeSet<>(expected);
        stale.removeAll(actual);
        assertTrue(stale.isEmpty(), "以下登记表在数据库中已不存在或不再含 tenant_id，请同步清理：\n" + stale);
    }

    @Test
    void faqOfOneTenantIsInvisibleToAnother() {
        Long id = faqService.create(
                TENANT_A,
                new FaqCommand(
                        "集成测试问题 " + System.nanoTime(), "答案", null, null, List.of("it"), List.of("同义问法"), 0, true),
                "it-test");

        assertTrue(faqService.find(TENANT_A, id).isPresent(), "本租户应能查到");
        assertTrue(faqService.find(TENANT_B, id).isEmpty(), "另一租户不应查到");
        assertThrows(BizException.class, () -> faqService.require(TENANT_B, id), "按 ID 强取应 404 语义");
        assertTrue(
                faqService.page(TENANT_B, null, 1, 50).records().stream()
                        .noneMatch(doc -> doc.id().equals(id)),
                "另一租户的列表不应包含该条");
    }

    @Test
    void everyExecutedTenantStatementCarriesTenantId() {
        SqlCapture.reset();
        assertOk(get("/api/v1/tenant/faq?page=1&size=10", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/category/tree", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/stat/overview?days=7", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/audit?page=1&size=10", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/webhook", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/phrase", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/feedback/todo", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/chitchat?page=1&size=10", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/llm-settings", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/llm-usage?page=1&size=10", ADMIN_TOKEN));

        assertOk(get("/api/v1/console/billing/overview", null));
        assertOk(get("/api/v1/console/billing/bills?page=1&size=10", null));
        assertOk(get("/api/v1/console/billing/ledger?page=1&size=10", null));
        assertOk(get("/api/v1/console/usage/overview", null));
        assertOk(get("/api/v1/console/apps", null));
        assertOk(get("/api/v1/console/model", null));
        assertOk(get("/api/v1/console/onboarding", null));
        assertOk(get("/api/v1/console/faq?page=1&size=10", null));
        assertOk(get("/api/v1/console/sensitive-words?page=1&size=10", null));

        assertOk(get("/api/v1/platform/tenant", PLATFORM_TOKEN));
        assertOk(get("/api/v1/platform/tenant/" + TENANT_A + "/faq?page=1&size=10", PLATFORM_TOKEN));
        assertOk(get("/api/v1/platform/billing/refunds?status=MANUAL_REVIEW&limit=10", PLATFORM_TOKEN));

        List<String> statements = SqlCapture.statements();
        assertTrue(statements.size() >= 20, "应捕获到足够多的真实 SQL（实际 " + statements.size() + " 条），检查测试令牌、会话与接口路径是否失效");

        Set<String> tenantTables = discoverTenantTables();
        List<String> violations = TenantSqlContract.violations(statements, tenantTables, ALLOWED);

        assertTrue(violations.isEmpty(), "以下语句读写租户表但未带 tenant_id，需补条件或加入白名单并写明理由：\n" + String.join("\n", violations));
        assertTrue(ALLOWED.size() <= 5, "白名单过多，说明隔离约束正在被逐条豁免");
    }

    private Set<String> discoverTenantTables() {
        return jdbc
                .queryForList(
                        "SELECT table_name FROM information_schema.columns "
                                + "WHERE table_schema = DATABASE() AND column_name = 'tenant_id'",
                        String.class)
                .stream()
                .map(table -> table.toLowerCase(Locale.ROOT))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private ResponseEntity<String> get(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token == null) {
            headers.add(HttpHeaders.COOKIE, "faq_console_session=" + consoleSession);
        } else if (PLATFORM_TOKEN.equals(token)) {
            headers.set("X-Platform-Token", token);
        } else {
            headers.set("X-Admin-Token", token);
        }
        return http.exchange(baseUrl() + path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    private static void assertOk(ResponseEntity<String> response) {
        assertEquals(200, response.getStatusCode().value(), "请求应成功，实际：" + response.getBody());
    }
}
