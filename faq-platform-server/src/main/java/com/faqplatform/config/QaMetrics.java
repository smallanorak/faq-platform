package com.faqplatform.config;

import com.faqplatform.core.event.AnswerCompletedEvent;
import com.faqplatform.core.model.AnswerResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 问答业务指标。
 *
 * <p>为什么监听事件而不是在 Pipeline 里埋点：埋点属于运维关注点，
 * 不应该让回答链路为了指标多一个依赖；事件已经在发布，监听器是零侵入的接入点。</p>
 *
 * <p>只打两个维度：{@code source}（FAQ/GENERATED/FALLBACK/REJECTED）与耗时。
 * 不再加 tenantId 标签——高基数标签会把 Prometheus 打爆，租户维度看统计接口。</p>
 */
@Component
public class QaMetrics {

    /** 已知答案来源：启动时全部预注册，保证冷启动第一次 scrape 就有指标行。 */
    private static final List<String> KNOWN_SOURCES =
            List.of("FAQ", "GENERATED", "FALLBACK", "REJECTED");

    private final MeterRegistry registry;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final Map<String, Timer> timers = new ConcurrentHashMap<>();

    public QaMetrics(MeterRegistry registry) {
        this.registry = registry;
        // 不预注册的话，第一条请求到达前 /actuator/prometheus 里没有 faq_qa_*，
        // Prometheus 的 rate() 在冷启动窗口是空的，面板会显示 "No data" 而不是 0。
        KNOWN_SOURCES.forEach(source -> {
            counter(source);
            timer(source);
        });
    }

    @EventListener
    public void onAnswerCompleted(AnswerCompletedEvent event) {
        AnswerResult result = event.result();
        if (result == null) {
            return;
        }
        String source = result.source() == null ? "UNKNOWN" : result.source().name();
        counter(source).increment();
        timer(source).record(Duration.ofMillis(Math.max(0, result.costMs())));
    }

    private Counter counter(String source) {
        return counters.computeIfAbsent(source, key -> Counter.builder("faq.qa.requests")
                .description("问答请求数，按答案来源区分")
                .tag("source", key)
                .register(registry));
    }

    private Timer timer(String source) {
        return timers.computeIfAbsent(source, key -> Timer.builder("faq.qa.latency")
                .description("问答处理耗时")
                .tag("source", key)
                .publishPercentileHistogram()
                .register(registry));
    }
}
