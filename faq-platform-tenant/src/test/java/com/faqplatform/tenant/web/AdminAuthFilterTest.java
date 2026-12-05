package com.faqplatform.tenant.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.tenant.TenantGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * 管理端鉴权：令牌缺失拒绝、令牌放行并绑定租户、租户头与令牌不一致拒绝、禁用租户拒绝。
 */
class AdminAuthFilterTest {

    private static final String TOKEN = "tok-tenant-1";

    private final AdminProperties adminProperties = new AdminProperties(
            true,
            "X-Admin-Token",
            List.of(new AdminProperties.AdminToken(TOKEN, 1L, "TENANT_ADMIN", "test-admin")),
            true);

    private final TenantProperties tenantProperties = new TenantProperties("X-Tenant-Id", "X-App-Id", "X-Trace-Id");

    private final TenantGuard guard = tenantId -> new TenantGuard.TenantPolicy(tenantId, "demo", 5000, 20);

    private final AdminAuthFilter filter =
            new AdminAuthFilter(adminProperties, tenantProperties, guard, new ObjectMapper());

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    void missingTokenRejected() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(null, null), response, (req, res) -> {});

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString(StandardCharsets.UTF_8).contains("AUTH401"));
    }

    @Test
    void validTokenBindsTenantAndClearsContext() throws Exception {
        AtomicReference<Long> tenantId = new AtomicReference<>();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request(TOKEN, null), response, (req, res) -> tenantId.set(TenantContext.tenantId()));

        assertEquals(200, response.getStatus());
        assertEquals(1L, tenantId.get());
        assertNull(TenantContext.get(), "过滤器结束必须清理上下文");
    }

    @Test
    void mismatchedTenantHeaderRejected() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(TOKEN, "2"), response, (req, res) -> {});

        assertEquals(403, response.getStatus(), "不能靠改请求头访问其他租户");
    }

    @Test
    void disabledTenantRejected() throws Exception {
        AdminAuthFilter rejecting = new AdminAuthFilter(
                adminProperties,
                tenantProperties,
                tenantId -> {
                    throw new BizException(ErrorCode.TENANT_DISABLED);
                },
                new ObjectMapper());
        MockHttpServletResponse response = new MockHttpServletResponse();

        rejecting.doFilter(request(TOKEN, null), response, (req, res) -> {});

        assertEquals(403, response.getStatus());
        assertNotNull(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private MockHttpServletRequest request(String token, String tenantHeader) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tenant/faq");
        if (token != null) {
            request.addHeader("X-Admin-Token", token);
        }
        if (tenantHeader != null) {
            request.addHeader("X-Tenant-Id", tenantHeader);
        }
        return request;
    }

    @Test
    void readonlyTokenAllowsGetButRejectsWrites() throws Exception {
        AdminProperties readonlyProps = new AdminProperties(
                true,
                "X-Admin-Token",
                List.of(new AdminProperties.AdminToken(TOKEN, 1L, "READONLY", "ro-admin")),
                true);
        AdminAuthFilter readonlyFilter =
                new AdminAuthFilter(readonlyProps, tenantProperties, guard, new ObjectMapper());

        MockHttpServletResponse getResponse = new MockHttpServletResponse();
        readonlyFilter.doFilter(request(TOKEN, null), getResponse, (req, res) -> {});
        assertEquals(200, getResponse.getStatus(), "只读令牌必须能读");

        MockHttpServletRequest post = new MockHttpServletRequest("POST", "/api/v1/tenant/faq");
        post.addHeader("X-Admin-Token", TOKEN);
        MockHttpServletResponse postResponse = new MockHttpServletResponse();
        readonlyFilter.doFilter(post, postResponse, (req, res) -> {});
        assertEquals(403, postResponse.getStatus(), "只读令牌不得写");
        assertTrue(postResponse.getContentAsString(StandardCharsets.UTF_8).contains("ACCESS403"));
    }

    @Test
    void tokenNameBecomesOperatorIdentity() throws Exception {
        AtomicReference<String> operator = new AtomicReference<>();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(
                request(TOKEN, null),
                response,
                (req, res) -> operator.set(TenantContext.get().appId()));

        assertEquals("test-admin", operator.get(), "operator 取自令牌名，不再信任请求头 X-App-Id");
    }

    @Test
    void platformPathIsNotGuardedByAdminToken() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Boolean> reached = new AtomicReference<>(false);

        filter.doFilter(
                new MockHttpServletRequest("GET", "/api/v1/platform/tenant"),
                response,
                (req, res) -> reached.set(true));

        assertTrue(reached.get(), "平台接口由 PlatformAuthFilter 独立鉴权，管理端过滤器必须让路");
    }
}
