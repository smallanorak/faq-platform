package com.faqplatform.openapi.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.net.IpPolicy;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.ClientIpResolver;
import com.faqplatform.openapi.support.ResolvedAppCredential;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class OpenApiIpProbeControllerTest {

    private final ClientIpResolver clientIpResolver = new ClientIpResolver("");

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    @Test
    void reportsMatchedCidrAndWouldAllow() {
        OpenApiIpProbeController controller = controller(IpPolicy.of("ENFORCE", List.of("203.0.113.0/24")));
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-1", "zh-CN"));

        ApiResponse<OpenApiIpProbeController.IpProbeResponse> response = controller.probe(request("203.0.113.9"));

        assertEquals("ENFORCE", response.data().mode());
        assertTrue(response.data().wouldAllow());
        assertEquals("203.0.113.0/24", response.data().matchedCidr());
    }

    @Test
    void observeMismatchReportsWouldDenyButNotMatch() {
        OpenApiIpProbeController controller = controller(IpPolicy.of("OBSERVE", List.of("203.0.113.0/24")));
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-1", "zh-CN"));

        ApiResponse<OpenApiIpProbeController.IpProbeResponse> response = controller.probe(request("198.51.100.8"));

        assertEquals("OBSERVE", response.data().mode());
        assertFalse(response.data().wouldAllow());
        assertNull(response.data().matchedCidr());
        assertEquals("198.51.100.8", response.data().clientIp());
    }

    private OpenApiIpProbeController controller(IpPolicy policy) {
        ResolvedAppCredential credential = new ResolvedAppCredential("demo-app", "secret-1234567890", 1L, 0, policy);
        return new OpenApiIpProbeController(appId -> Optional.of(credential), clientIpResolver);
    }

    private MockHttpServletRequest request(String remoteAddr) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/openapi/v1/ip-probe");
        request.setRemoteAddr(remoteAddr);
        return request;
    }
}
