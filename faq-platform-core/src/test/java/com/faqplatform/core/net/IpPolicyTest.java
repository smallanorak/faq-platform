package com.faqplatform.core.net;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class IpPolicyTest {

    @Test
    @DisplayName("OFF 永远放行且不要求规则")
    void offAlwaysAllows() {
        IpPolicy policy = IpPolicy.of("OFF", List.of());

        assertThat(policy.evaluate("203.0.113.9")).isEqualTo(IpPolicy.Decision.ALLOW);
    }

    @Test
    @DisplayName("OBSERVE 不匹配返回 WOULD_DENY，不拦截")
    void observeReturnsWouldDeny() {
        IpPolicy policy = IpPolicy.of("OBSERVE", List.of("203.0.113.0/24"));

        assertThat(policy.evaluate("203.0.113.10")).isEqualTo(IpPolicy.Decision.ALLOW);
        assertThat(policy.evaluate("198.51.100.10")).isEqualTo(IpPolicy.Decision.WOULD_DENY);
    }

    @Test
    @DisplayName("ENFORCE 不匹配或未知 IP 返回 DENY")
    void enforceDeniesUnmatched() {
        IpPolicy policy = IpPolicy.of("ENFORCE", List.of("203.0.113.0/24"));

        assertThat(policy.evaluate("203.0.113.10")).isEqualTo(IpPolicy.Decision.ALLOW);
        assertThat(policy.evaluate("198.51.100.10")).isEqualTo(IpPolicy.Decision.DENY);
        assertThat(policy.evaluate("unknown")).isEqualTo(IpPolicy.Decision.DENY);
    }

    @Test
    @DisplayName("重复 CIDR 与未知模式拒绝")
    void rejectsDuplicateAndUnknownMode() {
        assertThatThrownBy(() -> IpPolicy.of("ENFORCE", List.of("10.0.0.0/24", "10.0.0.7/24")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> IpPolicy.of("ALL", List.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
