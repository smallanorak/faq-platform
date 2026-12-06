package com.faqplatform.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

/**
 * 门户会话隔离：A 租户的会话拿不到 B 租户的 FAQ 与订单。
 *
 * <p>走真实注册流程（短信码在测试环境回显），不直接造会话，确保「账号→租户→会话」
 * 这条链上的租户归属也一起被验证。</p>
 */
@EnabledIf("com.faqplatform.it.ItDatabase#available")
@TestPropertySource(properties = {"faq.console.log-sms-code=true", "faq.console.sms-per-ip-per-hour=1000"})
class PortalIsolationItTest extends MySqlItBase {

    private static final String PHONE_A = "13900009001";

    private static final String PHONE_B = "13900009002";

    private Session sessionA;

    private Session sessionB;

    @AfterEach
    void cleanPortalAccounts() {
        for (String phone : List.of(PHONE_A, PHONE_B)) {
            List<Long> userIds =
                    jdbc.queryForList("SELECT id FROM user_account WHERE phone_masked = ?", Long.class, mask(phone));
            for (Long userId : userIds) {
                jdbc.update("DELETE FROM user_session WHERE user_id = ?", userId);
                jdbc.update("DELETE FROM user_tenant WHERE user_id = ?", userId);
                jdbc.update("DELETE FROM user_account WHERE id = ?", userId);
            }
        }
        for (Session session : new Session[] {sessionA, sessionB}) {
            if (session == null) {
                continue;
            }
            long tenantId = session.tenantId();
            jdbc.update("DELETE FROM faq_synonym WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM faq_version WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM faq_item WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM faq_category WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM qa_stat_daily WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM payment_order WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM ledger_entry WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM subscription WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM bill WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM tenant WHERE id = ?", tenantId);
        }
    }

    @Test
    void faqAndOrderOfOneTenantAreInvisibleToAnother() {
        sessionA = register("租户A", PHONE_A);
        sessionB = register("租户B", PHONE_B);

        long faqId = createFaq(sessionA, "A 租户的问题 " + System.nanoTime());
        assertTrue(getStatus(sessionA, "/api/v1/console/faq/" + faqId) == 200);
        ResponseEntity<Map> blocked = exchange(sessionB, HttpMethod.GET, "/api/v1/console/faq/" + faqId, null);
        assertEquals(404, blocked.getStatusCode().value());

        ResponseEntity<Map> order = exchange(
                sessionA,
                HttpMethod.POST,
                "/api/v1/console/billing/recharge",
                Map.of("amountCent", 1000, "channel", "MOCK"));
        assertEquals(200, order.getStatusCode().value());
        String outTradeNo = (String) data(order).get("outTradeNo");
        assertNotNull(outTradeNo);
        assertEquals(
                404,
                exchange(sessionB, HttpMethod.GET, "/api/v1/console/billing/orders/" + outTradeNo, null)
                        .getStatusCode()
                        .value());
    }

    private Session register(String tenantName, String phone) {
        ResponseEntity<Map> sms = http.postForEntity(
                baseUrl() + "/api/v1/console/auth/sms/send",
                json(Map.of("phone", phone, "scene", "REGISTER")),
                Map.class);
        assertEquals(200, sms.getStatusCode().value());
        String code = (String) data(sms).get("devCode");
        assertNotNull(code, "测试环境应回显短信验证码");

        ResponseEntity<Map> registered = http.postForEntity(
                baseUrl() + "/api/v1/console/auth/register",
                json(Map.of(
                        "phone", phone,
                        "smsCode", code,
                        "password", "Passw0rd!123",
                        "tenantName", tenantName)),
                Map.class);
        assertEquals(200, registered.getStatusCode().value());
        long tenantId = Long.parseLong(String.valueOf(data(registered).get("tenantId")));
        String session = cookie(registered, "faq_console_session");
        String csrf = cookie(registered, "faq_console_csrf");
        assertNotNull(session);
        assertNotNull(csrf);
        return new Session(tenantId, session, csrf);
    }

    private long createFaq(Session session, String question) {
        ResponseEntity<Map> created = exchange(
                session,
                HttpMethod.POST,
                "/api/v1/console/faq",
                Map.of("question", question, "answer", "答案", "publish", false));
        assertEquals(200, created.getStatusCode().value());
        return Long.parseLong(String.valueOf(created.getBody().get("data")));
    }

    private int getStatus(Session session, String path) {
        return exchange(session, HttpMethod.GET, path, null).getStatusCode().value();
    }

    private ResponseEntity<Map> exchange(Session session, HttpMethod method, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.add(
                HttpHeaders.COOKIE, "faq_console_session=" + session.token() + "; faq_console_csrf=" + session.csrf());
        headers.add("X-CSRF-Token", session.csrf());
        headers.setContentType(MediaType.APPLICATION_JSON);
        return http.exchange(baseUrl() + path, method, new HttpEntity<>(body, headers), Map.class);
    }

    private static HttpEntity<Object> json(Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(body, headers);
    }

    private static Map<?, ?> data(ResponseEntity<Map> response) {
        return (Map<?, ?>) response.getBody().get("data");
    }

    private static String cookie(ResponseEntity<?> response, String name) {
        List<String> cookies = response.getHeaders().get(HttpHeaders.SET_COOKIE);
        if (cookies == null) {
            return null;
        }
        return cookies.stream()
                .filter(value -> value.startsWith(name + "="))
                .map(value -> value.substring(name.length() + 1, value.indexOf(';')))
                .findFirst()
                .orElse(null);
    }

    private static String mask(String phone) {
        return phone.substring(0, 3) + "****" + phone.substring(7);
    }

    private record Session(long tenantId, String token, String csrf) {}
}
