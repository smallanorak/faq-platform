package com.faqplatform.account.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 口令哈希：格式自描述、错误口令拒绝、损坏密文不抛异常。
 */
class PasswordHasherTest {

    private final PasswordHasher hasher = new PasswordHasher();

    @Test
    @DisplayName("哈希后可校验，同一口令两次哈希结果不同（随机盐）")
    void hashesAndMatches() {
        String first = hasher.hash("Passw0rd!");
        String second = hasher.hash("Passw0rd!");

        assertThat(first).startsWith("pbkdf2$310000$");
        assertThat(first).isNotEqualTo(second);
        assertThat(hasher.matches("Passw0rd!", first)).isTrue();
        assertThat(hasher.matches("Passw0rd!", second)).isTrue();
    }

    @Test
    @DisplayName("错误口令与损坏密文一律返回 false")
    void rejectsBadInput() {
        String stored = hasher.hash("Passw0rd!");

        assertThat(hasher.matches("passw0rd!", stored)).isFalse();
        assertThat(hasher.matches("Passw0rd!", null)).isFalse();
        assertThat(hasher.matches("Passw0rd!", "plain-text")).isFalse();
        assertThat(hasher.matches("Passw0rd!", "bcrypt$1$x$y")).isFalse();
        assertThat(hasher.matches("Passw0rd!", "pbkdf2$abc$notbase64$notbase64"))
                .isFalse();
    }

    @Test
    @DisplayName("迭代次数低于基线的密文提示需要重算")
    void detectsWeakHash() {
        assertThat(hasher.needsRehash(null)).isTrue();
        assertThat(hasher.needsRehash("pbkdf2$1000$c2FsdA==$aGFzaA==")).isTrue();
        assertThat(hasher.needsRehash(hasher.hash("Passw0rd!"))).isFalse();
    }
}
