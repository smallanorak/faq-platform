package com.faqplatform.account.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientIpResolverTest {

    private static MockHttpServletRequest request(String remoteAddr, String forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        if (forwardedFor != null) {
            request.addHeader("X-Forwarded-For", forwardedFor);
        }
        return request;
    }

    @Test
    @DisplayName("未配置可信代理时忽略 X-Forwarded-For")
    void ignoresForwardedForWithoutTrustedProxies() {
        ClientIpResolver resolver = new ClientIpResolver("");

        assertThat(resolver.resolve(request("10.0.0.1", "1.2.3.4"))).isEqualTo("10.0.0.1");
    }

    @Test
    @DisplayName("请求来自可信代理时取 XFF 中的客户端地址")
    void resolvesForwardedForFromTrustedProxy() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.0/8");

        assertThat(resolver.resolve(request("10.0.0.1", "1.2.3.4"))).isEqualTo("1.2.3.4");
    }

    @Test
    @DisplayName("从右向左跳过可信代理，忽略左侧伪造地址")
    void skipsTrustedHopsFromRightToLeft() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.0/8");

        assertThat(resolver.resolve(request("10.0.0.1", "1.2.3.4, 10.0.0.2"))).isEqualTo("1.2.3.4");
    }

    @Test
    @DisplayName("请求直接来自不可信地址时不读取 XFF")
    void ignoresForwardedForFromUntrustedRemote() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.0/8");

        assertThat(resolver.resolve(request("192.168.1.10", "1.2.3.4"))).isEqualTo("192.168.1.10");
    }
}
