package com.faqplatform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 投递队列水位：两个状态共用一次查询，冲突或抖动时不影响 scrape。
 */
class DeliveryQueueGaugesTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    /**
     * 必须用字段强引用住。
     * <p>Micrometer 的 Gauge 只持有被观测对象的弱引用：实例一旦被 GC，{@code value()} 直接返回 NaN。
     * 生产里 {@code @Component} 由容器持有不会发生；测试里如果写成 {@code new X().bindTo(r)} 这种
     * 一次性表达式，跑整套测试时 GC 一到就会偶发 NaN。这个坑在单独跑该测试类时看不出来。
     */
    private DeliveryQueueGauges gauges;

    @Test
    void twoGaugesShareOneQueryPerScrape() {
        when(jdbc.queryForList(anyString()))
                .thenReturn(List.of(Map.of("status", "PENDING", "cnt", 7L), Map.of("status", "FAILED", "cnt", 2L)));
        gauges = new DeliveryQueueGauges(jdbc);
        gauges.bindTo(registry);

        assertThat(pending()).isEqualTo(7.0);
        assertThat(failed()).isEqualTo(2.0);
        verify(jdbc, times(1)).queryForList(anyString());
    }

    @Test
    void reusesSnapshotWithinCacheWindow() {
        when(jdbc.queryForList(anyString())).thenReturn(List.of(Map.of("status", "PENDING", "cnt", 3L)));
        gauges = new DeliveryQueueGauges(jdbc);
        gauges.bindTo(registry);

        assertThat(pending()).isEqualTo(3.0);
        assertThat(pending()).isEqualTo(3.0);
        assertThat(pending()).isEqualTo(3.0);

        verify(jdbc, times(1)).queryForList(anyString());
    }

    @Test
    void reportsZeroWhenQueryFails() {
        when(jdbc.queryForList(anyString())).thenThrow(new IllegalStateException("db down"));
        gauges = new DeliveryQueueGauges(jdbc);
        gauges.bindTo(registry);

        assertThat(pending()).isZero();
        assertThat(failed()).isZero();
    }

    @Test
    void missingStatusReportsZero() {
        when(jdbc.queryForList(anyString())).thenReturn(List.of(Map.of("status", "PENDING", "cnt", 5L)));
        gauges = new DeliveryQueueGauges(jdbc);
        gauges.bindTo(registry);

        assertThat(pending()).isEqualTo(5.0);
        assertThat(failed()).isZero();
    }

    private double pending() {
        return registry.get("faq.webhook.delivery")
                .tag("status", "PENDING")
                .gauge()
                .value();
    }

    private double failed() {
        return registry.get("faq.webhook.delivery")
                .tag("status", "FAILED")
                .gauge()
                .value();
    }
}
