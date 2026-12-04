package com.faqplatform.config;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 投递队列的实时水位。
 *
 * <p>为什么用 Gauge 查库而不是在业务代码里维护计数：投递状态由调度任务改写，
 * 进程重启后内存计数会归零；直接读表得到的值永远和 {@code webhook_delivery} 一致。
 * 两个查询都走 {@code idx_delivery_due(status, next_retry_at)}，单次成本可忽略。</p>
 */
@Component
public class DeliveryQueueGauges implements MeterBinder {

    private final JdbcTemplate jdbc;

    public DeliveryQueueGauges(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        gauge(registry, "PENDING", "待投递的 WebHook 记录数（积压报警看这个）");
        gauge(registry, "FAILED", "达到最大尝试次数后失败的 WebHook 记录数");
    }

    private void gauge(MeterRegistry registry, String status, String description) {
        Gauge.builder("faq.webhook.delivery", jdbc, template -> count(template, status))
                .description(description)
                .tag("status", status)
                .register(registry);
    }

    private static double count(JdbcTemplate jdbc, String status) {
        try {
            Long value = jdbc.queryForObject(
                    "SELECT COUNT(1) FROM webhook_delivery WHERE status = ?", Long.class, status);
            return value == null ? 0 : value;
        } catch (RuntimeException ex) {
            // 指标不该让 scrape 失败：数据库抖动时先按 0 处理，下一次再取真实值
            return 0;
        }
    }
}
