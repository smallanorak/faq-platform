package com.faqplatform.core.net;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CidrBlockTest {

    @Test
    @DisplayName("IPv4 主机位会被规范化")
    void masksHostBits() {
        CidrBlock block = CidrBlock.parse("10.0.0.7/24");

        assertThat(block.canonical()).isEqualTo("10.0.0.0/24");
        assertThat(block.matches("10.0.0.200")).isTrue();
        assertThat(block.matches("10.0.1.1")).isFalse();
    }

    @Test
    @DisplayName("IPv6 与 IPv4-mapped IPv6 都按字节前缀匹配")
    void matchesIpv6AndMappedAddress() {
        CidrBlock v6 = CidrBlock.parse("2001:db8::/32");
        assertThat(v6.matches("2001:db8::1")).isTrue();
        assertThat(v6.matches("2001:db9::1")).isFalse();

        CidrBlock v4 = CidrBlock.parse("192.0.2.0/24");
        assertThat(v4.matches("::ffff:192.0.2.10")).isTrue();
    }

    @Test
    @DisplayName("非法 CIDR、域名、zone id 与 /0 被拒绝")
    void rejectsInvalidInput() {
        assertThatThrownBy(() -> CidrBlock.parse("example.com/24")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CidrBlock.parse("10.0.0.1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CidrBlock.parse("10.0.0.1/33")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CidrBlock.parse("fe80::1%eth0/64")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CidrBlock.parse("0.0.0.0/0")).isInstanceOf(IllegalArgumentException.class);
    }
}
