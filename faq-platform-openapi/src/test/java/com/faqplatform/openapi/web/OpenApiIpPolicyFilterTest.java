package com.faqplatform.openapi.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.net.IpPolicy;
import com.faqplatform.core.web.ClientIpResolver;
import com.faqplatform.openapi.support.ResolvedAppCredential;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class OpenApiIpPolicyFilterTest {

    private final ClientIpResolver clientIpResolver = new ClientIpResolver("");

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    @Test
    void enforceAllowsMatchedIp() throws Exception {
        OpenApiIpPolicyFilter filter = filter(IpPolicy.of("ENFORCE", List.of("203.0.113.0/24")));
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-1", "zh-CN"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean passed = new AtomicBoolean();

        filter.doFilter(request("203.0.113.9", "/openapi/v1/qa/ask"), response, (req, res) -> passed.set(true));

        assertTrue(passed.get());
        assertEquals(200, response.getStatus());
    }

    @Test
    void enforceRejectsUnmatchedIpWithAuth406() throws Exception {
        OpenApiIpPolicyFilter filter = filter(IpPolicy.of("ENFORCE", List.of("203.0.113.0/24")));
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-1", "zh-CN"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean passed = new AtomicBoolean();

        filter.doFilter(request("198.51.100.8", "/openapi/v1/qa/ask"), response, (req, res) -> passed.set(true));

        assertFalse(passed.get());
        assertEquals(403, response.getStatus());
        assertTrue(response.getContentAsString(StandardCharsets.UTF_8).contains("AUTH406"));
    }

    @Test
    void observeOnlyLogsAndPasses() throws Exception {
        OpenApiIpPolicyFilter filter = filter(IpPolicy.of("OBSERVE", List.of("203.0.113.0/24")));
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-1", "zh-CN"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean passed = new AtomicBoolean();

        filter.doFilter(request("198.51.100.8", "/openapi/v1/qa/ask"), response, (req, res) -> passed.set(true));

        assertTrue(passed.get());
        assertEquals(200, response.getStatus());
    }

    @Test
    void forgedForwardedForDoesNotBypassWhenRemoteIsUntrusted() throws Exception {
        OpenApiIpPolicyFilter filter = filter(IpPolicy.of("ENFORCE", List.of("203.0.113.0/24")));
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-1", "zh-CN"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean passed = new AtomicBoolean();
        MockHttpServletRequest request = request("198.51.100.8", "/openapi/v1/qa/ask");
        request.addHeader("X-Forwarded-For", "203.0.113.9");

        filter.doFilter(request, response, (req, res) -> passed.set(true));

        assertFalse(passed.get(), "不可信来源伪造 XFF 不能命中白名单");
        assertEquals(403, response.getStatus());
    }

    @Test
    void usesCredentialAttachedBySignatureFilterInsteadOfReloading() throws Exception {
        ResolvedAppCredential credential =
                new ResolvedAppCredential("demo-app", "secret-1234567890", 1L, 0, IpPolicy.denyAll());
        OpenApiIpPolicyFilter filter =
                new OpenApiIpPolicyFilter(appId -> Optional.empty(), clientIpResolver, new ObjectMapper(), null);
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-1", "zh-CN"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean passed = new AtomicBoolean();
        MockHttpServletRequest request = request("198.51.100.8", "/openapi/v1/qa/ask");
        request.setAttribute(OpenApiSignatureFilter.CREDENTIAL_ATTRIBUTE, credential);

        filter.doFilter(request, response, (req, res) -> passed.set(true));

        assertFalse(passed.get(), "已验签请求不能因二次解析失败而绕过 IP 策略");
        assertEquals(403, response.getStatus());
    }

    @Test
    void probePathBypassesIpPolicy() throws Exception {
        OpenApiIpPolicyFilter filter = filter(IpPolicy.denyAll());
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-1", "zh-CN"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean passed = new AtomicBoolean();

        filter.doFilter(request("198.51.100.8", "/openapi/v1/ip-probe"), response, (req, res) -> passed.set(true));

        assertTrue(passed.get(), "探测接口必须在 ENFORCE 空规则下仍可访问");
        assertEquals(200, response.getStatus());
    }

    private OpenApiIpPolicyFilter filter(IpPolicy policy) {
        ResolvedAppCredential credential = new ResolvedAppCredential("demo-app", "secret-1234567890", 1L, 0, policy);
        return new OpenApiIpPolicyFilter(appId -> Optional.of(credential), clientIpResolver, new ObjectMapper(), null);
    }

    private MockHttpServletRequest request(String remoteAddr, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setRemoteAddr(remoteAddr);
        return request;
    }
}
