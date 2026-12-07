package com.faqplatform.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.openapi.support.AppCredentialStore;
import com.faqplatform.openapi.support.SignatureVerifier;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * 链路：IP 白名单在真实签名、限流过滤器之后生效，探测接口不受白名单拦截。
 */
@EnabledIf("com.faqplatform.it.ItDatabase#available")
class OpenApiIpPolicyItTest extends MySqlItBase {

    private static final String ASK_PATH = "/openapi/v1/qa/ask";

    private static final String PROBE_PATH = "/openapi/v1/ip-probe";

    @Autowired(required = false)
    private AppCredentialStore credentialStore;

    @Test
    void enforceRejectsButProbeStillWorks() {
        jdbc.update(
                "UPDATE tenant_app SET ip_policy_mode = 'ENFORCE' WHERE tenant_id = ? AND app_id = ?",
                TENANT_A,
                APP_ID);
        jdbc.update(
                "INSERT INTO tenant_app_ip_rule (tenant_id, app_id, cidr, remark, enabled) "
                        + "VALUES (?, ?, '10.0.0.0/8', 'IT 办公网', 1)",
                TENANT_A,
                APP_ID);
        if (credentialStore != null) {
            credentialStore.invalidate(APP_ID);
        }

        ResponseEntity<String> ask = exchange(ASK_PATH, HttpMethod.POST, "{\"question\":\"如何申请账号\"}");
        assertEquals(403, ask.getStatusCode().value(), ask.getBody());
        assertTrue(ask.getBody().contains("AUTH406"), ask.getBody());

        ResponseEntity<String> probe = exchange(PROBE_PATH, HttpMethod.GET, "");
        assertEquals(200, probe.getStatusCode().value(), probe.getBody());
        assertTrue(probe.getBody().contains("\"mode\":\"ENFORCE\""), probe.getBody());
        assertTrue(probe.getBody().contains("127.0.0.1"), probe.getBody());
    }

    @Test
    void enforceAllowsWhitelistedIp() {
        jdbc.update(
                "UPDATE tenant_app SET ip_policy_mode = 'ENFORCE' WHERE tenant_id = ? AND app_id = ?",
                TENANT_A,
                APP_ID);
        jdbc.update(
                "INSERT INTO tenant_app_ip_rule (tenant_id, app_id, cidr, remark, enabled) "
                        + "VALUES (?, ?, '127.0.0.1/32', 'IT 本机', 1)",
                TENANT_A,
                APP_ID);
        if (credentialStore != null) {
            credentialStore.invalidate(APP_ID);
        }

        ResponseEntity<String> ask = exchange(ASK_PATH, HttpMethod.POST, "{\"question\":\"如何申请账号\"}");

        assertEquals(200, ask.getStatusCode().value(), ask.getBody());
    }

    @Test
    void platformCanForceOffAndRestoreCalling() {
        jdbc.update(
                "UPDATE tenant_app SET ip_policy_mode = 'ENFORCE' WHERE tenant_id = ? AND app_id = ?",
                TENANT_A,
                APP_ID);
        jdbc.update(
                "INSERT INTO tenant_app_ip_rule (tenant_id, app_id, cidr, remark, enabled) "
                        + "VALUES (?, ?, '10.0.0.0/8', 'IT 办公网', 1)",
                TENANT_A,
                APP_ID);
        if (credentialStore != null) {
            credentialStore.invalidate(APP_ID);
        }

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Platform-Token", PLATFORM_TOKEN);
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> forced = http.exchange(
                baseUrl() + "/api/v1/platform/app/" + APP_ID + "/ip-policy/off",
                HttpMethod.PUT,
                new HttpEntity<>("", headers),
                String.class);

        assertEquals(200, forced.getStatusCode().value(), forced.getBody());
        assertEquals(
                "OFF",
                jdbc.queryForObject(
                        "SELECT ip_policy_mode FROM tenant_app WHERE tenant_id = ? AND app_id = ?",
                        String.class,
                        TENANT_A,
                        APP_ID));
        assertEquals(
                200,
                exchange(ASK_PATH, HttpMethod.POST, "{\"question\":\"如何申请账号\"}")
                        .getStatusCode()
                        .value());
    }

    private ResponseEntity<String> exchange(String path, HttpMethod method, String body) {
        String nonce = UUID.randomUUID().toString().replace("-", "");
        long timestamp = Instant.now().getEpochSecond();
        String signature =
                SignatureVerifier.sign(APP_SECRET, APP_ID, method.name(), path, String.valueOf(timestamp), nonce, body);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-App-Id", APP_ID);
        headers.set("X-Timestamp", String.valueOf(timestamp));
        headers.set("X-Nonce", nonce);
        headers.set("X-Signature", signature);
        return http.exchange(baseUrl() + path, method, new HttpEntity<>(body, headers), String.class);
    }
}
