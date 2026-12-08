package com.faqplatform.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * 页面开关：关掉时受控页面 404 且不进入后续链路，打开时正常放行。
 *
 * <p>受控范围是 {@code /admin/} 前端入口、{@code /admin.html} 兼容入口与 {@code /demo.html}
 * ——后者内置演示凭据，只关管理台不算收口。</p>
 */
class AdminUiGateFilterTest {

    @Test
    void disabledReturns404AndStopsChain() throws Exception {
        AdminUiGateFilter filter = new AdminUiGateFilter(false);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin.html");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(404, response.getStatus());
        assertNull(chain.getRequest(), "关闭时不应继续走后续链路");
    }

    @Test
    void disabledAlsoBlocksDemoPage() throws Exception {
        AdminUiGateFilter filter = new AdminUiGateFilter(false);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/demo.html");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(404, response.getStatus(), "demo 页内置演示凭据，必须与管理台一起关闭");
        assertNull(chain.getRequest());
    }

    @Test
    void enabledPassesThrough() throws Exception {
        AdminUiGateFilter filter = new AdminUiGateFilter(true);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin.html");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        assertNotNull(chain.getRequest(), "打开时应继续走后续链路");
    }

    @Test
    void disabledBlocksAdminHistoryRoute() throws Exception {
        AdminUiGateFilter filter = new AdminUiGateFilter(false);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin/faq");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(404, response.getStatus());
        assertNull(chain.getRequest());
    }

    @Test
    void disabledStillServesAdminAssets() throws Exception {
        AdminUiGateFilter filter = new AdminUiGateFilter(false);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin/assets/index-abc.js");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        assertNotNull(chain.getRequest(), "关闭入口不应连带拦截静态资源");
    }

    @Test
    void disabledDoesNotBlockOtherPaths() throws Exception {
        AdminUiGateFilter filter = new AdminUiGateFilter(false);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        assertNotNull(chain.getRequest(), "只拦受控页面，其它路径照常");
    }
}
