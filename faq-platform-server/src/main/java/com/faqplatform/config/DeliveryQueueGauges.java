package com.faqplatform.config;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 投递队列的实时水位。
 *
 * <p>为什么用 Gauge 查库而不是在业务代码里维护计数：投递状态由调度任务改写，
 * 进程重启后内存计数会归零；直接读表得到的值永远和 {@code webhook_delivery} 一致。</p>
 *
 * <p>两个状态共用一次查询和一份短缓存：Prometheus 每次 scrape 会依次读取所有 Gauge，
 * 原实现每个 Gauge 各发一条 {@code COUNT(1)}，一次 scrape 就是两次全表条件统计。
 * 现在一次 {@code GROUP BY status} 同时拿到两个值，并在 {@link #CACHE_MILLIS} 内复用——
 * 监控数据的时效性要求远低于这 5 秒。</p>
 *
 * <p>本类是 Spring 单例，由容器强引用。Micrometer 的 Gauge 只持有被观测对象的弱引用，
 * 所以不能在别处以「临时对象 + bindTo」的方式使用：对象被回收后 {@code value()} 会静默返回 NaN。</p>
 */
@Component
public class DeliveryQueueGauges implements MeterBinder {

    private static final Logger log = LoggerFactory.getLogger(DeliveryQueueGauges.class);

    /** 缓存窗口：一次 scrape 内两个 Gauge 必然落在同一窗口，只触发一次查库。 */
    static final long CACHE_MILLIS = 5_000;

    private static final String SQL_COUNTS = "SELECT status, COUNT(1) AS cnt FROM webhook_delivery "
            + "WHERE status IN ('PENDING', 'FAILED') GROUP BY status";

    private final JdbcTemplate jdbc;

    /** 当前快照，volatile 保证多线程读到完整的 (pending, failed, at) 三元组。 */
    private volatile Snapshot snapshot = Snapshot.EMPTY;

    public DeliveryQueueGauges(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("faq.webhook.delivery", this, DeliveryQueueGauges::pendingCount)
                .description("待投递的 WebHook 记录数（积压报警看这个）")
                .tag("status", "PENDING")
                .register(registry);
        Gauge.builder("faq.webhook.delivery", this, DeliveryQueueGauges::failedCount)
                .description("达到最大尝试次数后失败的 WebHook 记录数")
                .tag("status", "FAILED")
                .register(registry);
    }

    private double pendingCount() {
        return current().pending();
    }

    private double failedCount() {
        return current().failed();
    }

    private Snapshot current() {
        Snapshot cached = snapshot;
        if (System.currentTimeMillis() - cached.at() < CACHE_MILLIS) {
            return cached;
        }
        synchronized (this) {
            cached = snapshot;
            long now = System.currentTimeMillis();
            if (now - cached.at() < CACHE_MILLIS) {
                // 另一个线程刚刷新过
                return cached;
            }
            Snapshot fresh = load();
            snapshot = fresh;
            return fresh;
        }
    }

    private Snapshot load() {
        long pending = 0;
        long failed = 0;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(SQL_COUNTS);
            for (Map<String, Object> row : rows) {
                Object status = row.get("status");
                Object count = row.get("cnt");
                if (!(count instanceof Number number)) {
                    continue;
                }
                if ("PENDING".equals(status)) {
                    pending = number.longValue();
                } else if ("FAILED".equals(status)) {
                    failed = number.longValue();
                }
            }
        } catch (RuntimeException ex) {
            // 指标不该让 scrape 失败：数据库抖动时先按 0 处理，窗口过后再重试
            log.warn("读取 WebHook 投递队列水位失败，本次按 0 上报：{}", ex.getMessage());
        }
        return new Snapshot(pending, failed, System.currentTimeMillis());
    }

    /** 两个状态的一次性快照，{@code at} 为采集时刻。 */
    private record Snapshot(long pending, long failed, long at) {

        static final Snapshot EMPTY = new Snapshot(0, 0, 0);
    }
}
