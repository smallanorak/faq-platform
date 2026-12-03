package com.faqplatform.config;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 业务指标：把异步事件线程池的排队与活跃情况暴露到 {@code /actuator/metrics}。
 * <p>只注册 Gauge（读实时值，无采样开销）。Hikari / JVM / HTTP 指标由 actuator 自带。</p>
 */
@Configuration(proxyBeanMethods = false)
public class TaskExecutorMetrics {

    public TaskExecutorMetrics() {
    }

    @Bean
    public Gauge qaEventQueueSize(@Qualifier("qaEventListener") ThreadPoolTaskExecutor executor,
                                  MeterRegistry registry) {
        return Gauge.builder("faq.qa.event.queue.size", executor,
                        pool -> pool.getThreadPoolExecutor().getQueue().size())
                .description("异步埋点线程池排队任务数")
                .register(registry);
    }

    @Bean
    public Gauge qaEventActive(@Qualifier("qaEventListener") ThreadPoolTaskExecutor executor,
                               MeterRegistry registry) {
        return Gauge.builder("faq.qa.event.active", executor,
                        pool -> pool.getThreadPoolExecutor().getActiveCount())
                .description("异步埋点线程池正在执行的任务数")
                .register(registry);
    }

    @Bean
    public Gauge qaEventCompleted(@Qualifier("qaEventListener") ThreadPoolTaskExecutor executor,
                                  MeterRegistry registry) {
        return Gauge.builder("faq.qa.event.completed", executor,
                        pool -> pool.getThreadPoolExecutor().getCompletedTaskCount())
                .description("异步埋点线程池累计完成的任务数")
                .register(registry);
    }
}
