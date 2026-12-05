package com.faqplatform.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.faq.service.FaqCommand;
import com.faqplatform.faq.service.FaqService;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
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
 * <p>两层验证：行为层——B 租户拿不到 A 租户的数据；契约层——扫描本轮真实下发的 SQL，
 * 凡读租户表的语句必须带 {@code tenant_id}（平台级跨租户查询走显式白名单）。
 * 这一层才是"机制"，能拦住以后新增查询漏写 tenant_id。</p>
 */
@EnabledIf("com.faqplatform.it.ItDatabase#available")
class TenantIsolationItTest extends MySqlItBase {

    /** 业务租户表：读取必须带 tenant_id。tenant 是平台表，不在此列。 */
    private static final List<String> TENANT_TABLES = List.of(
            "tenant_app",
            "faq_category",
            "faq_item",
            "faq_synonym",
            "faq_version",
            "qa_call_log",
            "faq_feedback",
            "qa_stat_daily",
            "tenant_webhook",
            "webhook_delivery",
            "audit_log",
            "tenant_phrase");

    /**
     * 显式白名单：每条都要写清为什么允许跨租户。白名单超过 5 条说明隔离在退化。
     */
    private static final List<Allowed> ALLOWED = List.of(
            new Allowed(Pattern.compile("(?i)FROM TENANT_APP\\b"), "平台端应用治理：app_id 全局唯一，平台管理员本就跨租户"),
            new Allowed(
                    Pattern.compile("(?i)FROM WEBHOOK_DELIVERY D JOIN TENANT_WEBHOOK H"),
                    "投递调度全局扫描到期记录，逐条按记录内的 tenant_id 使用，不向调用方暴露"));

    @Autowired
    private FaqService faqService;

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
    void everyExecutedReadOfTenantDataFiltersByTenantId() {
        SqlCapture.reset();
        assertOk(get("/api/v1/tenant/faq?page=1&size=10", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/category/tree", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/stat/overview?days=7", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/audit?page=1&size=10", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/webhook", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/phrase", ADMIN_TOKEN));
        assertOk(get("/api/v1/tenant/feedback/todo", ADMIN_TOKEN));
        assertOk(get("/api/v1/platform/tenant", PLATFORM_TOKEN));

        List<String> statements = SqlCapture.statements();
        assertTrue(statements.size() >= 8, "应捕获到真实下发的 SQL（实际 " + statements.size() + " 条），检查测试令牌与接口路径是否失效");

        List<String> violations = statements.stream()
                .map(sql -> sql.replaceAll("\\s+", " ").trim())
                .filter(TenantIsolationItTest::readsTenantData)
                .filter(sql -> !sql.toUpperCase(Locale.ROOT).contains("TENANT_ID"))
                .filter(sql -> ALLOWED.stream()
                        .noneMatch(allowed -> allowed.pattern().matcher(sql).find()))
                .distinct()
                .toList();

        assertTrue(
                violations.isEmpty(), "以下查询读取租户表但未按 tenant_id 过滤，需补条件或加入白名单并写明理由：\n" + String.join("\n", violations));
        assertTrue(ALLOWED.size() <= 5, "白名单过多，说明隔离约束正在被逐条豁免");
    }

    private static boolean readsTenantData(String sql) {
        String upper = sql.toUpperCase(Locale.ROOT);
        if (!upper.startsWith("SELECT") && !upper.startsWith("WITH")) {
            return false;
        }
        return TENANT_TABLES.stream().anyMatch(table -> Pattern.compile("\\b" + table.toUpperCase(Locale.ROOT) + "\\b")
                .matcher(upper)
                .find());
    }

    private ResponseEntity<String> get(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(PLATFORM_TOKEN.equals(token) ? "X-Platform-Token" : "X-Admin-Token", token);
        return http.exchange(baseUrl() + path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    private static void assertOk(ResponseEntity<String> response) {
        assertEquals(200, response.getStatusCode().value(), "请求应成功，实际：" + response.getBody());
    }

    private record Allowed(Pattern pattern, String reason) {}
}
