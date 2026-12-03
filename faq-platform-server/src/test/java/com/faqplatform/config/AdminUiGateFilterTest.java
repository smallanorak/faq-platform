package com.faqplatform.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 管理台页面开关：关掉时 404 且不进入后续链路，打开时正常放行，并且只拦 {@code /admin.html}。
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
    void disabledDoesNotBlockOtherPaths() throws Exception {
        AdminUiGateFilter filter = new AdminUiGateFilter(false);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        assertNotNull(chain.getRequest(), "只拦 /admin.html，其它路径照常");
    }
}
