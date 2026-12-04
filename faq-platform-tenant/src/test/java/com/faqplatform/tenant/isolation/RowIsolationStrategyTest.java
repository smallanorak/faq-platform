package com.faqplatform.tenant.isolation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 行级隔离策略：缓存 key 与索引名必须带上租户维度。
 *
 * <p>这个类没有业务逻辑，但它产出的字符串是跨租户隔离的最后一道物理屏障：缓存 key 少了租户段，
 * 或者索引名拼接顺序反了，都会让两个租户读到同一份数据，而且这种错误在单租户测试里完全看不出来。
 * 所以这里断言的重点不是「拼出来是什么」，而是「不同租户不撞车」。
 */
class RowIsolationStrategyTest {

    private final RowIsolationStrategy strategy = new RowIsolationStrategy();

    @Test
    @DisplayName("策略标识为 row")
    void nameIsRow() {
        assertThat(strategy.name()).isEqualTo("row");
    }

    @Test
    @DisplayName("缓存 key 带租户前缀")
    void cacheKeyCarriesTenant() {
        assertThat(strategy.cacheKey(1L, "faq:list")).isEqualTo("faq:1:faq:list");
    }

    @Test
    @DisplayName("不同租户的缓存 key 永不相等，即使业务 key 完全一样")
    void cacheKeysNeverCollideAcrossTenants() {
        assertThat(strategy.cacheKey(1L, "hot")).isNotEqualTo(strategy.cacheKey(2L, "hot"));
        // 前缀型碰撞：tenant=1 + key="1:x" 与 tenant=11 + key="x" 也必须不同。
        assertThat(strategy.cacheKey(1L, "1:x")).isNotEqualTo(strategy.cacheKey(11L, "x"));
    }

    @Test
    @DisplayName("索引名以租户结尾")
    void indexNameEndsWithTenant() {
        assertThat(strategy.indexName(7L, "faq")).isEqualTo("faq_faq_7");
    }

    @Test
    @DisplayName("不同租户的索引名永不相等，即使基础名一样")
    void indexNamesNeverCollideAcrossTenants() {
        assertThat(strategy.indexName(1L, "faq")).isNotEqualTo(strategy.indexName(2L, "faq"));
        // tenant=1 与 tenant=11 只有一位数字之差，不能靠前缀匹配区分。
        assertThat(strategy.indexName(1L, "faq")).isNotEqualTo(strategy.indexName(11L, "faq"));
    }

    @Test
    @DisplayName("同一租户、同一 key 的缓存 key 稳定可复现")
    void cacheKeyIsStable() {
        assertThat(strategy.cacheKey(42L, "k")).isEqualTo(strategy.cacheKey(42L, "k"));
    }
}
