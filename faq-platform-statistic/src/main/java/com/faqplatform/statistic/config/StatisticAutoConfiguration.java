package com.faqplatform.statistic.config;

import com.faqplatform.core.context.TraceTaskDecorator;
import com.faqplatform.statistic.AuditLogQuery;
import com.faqplatform.statistic.AuditLogRecorder;
import com.faqplatform.statistic.CallLogQuery;
import com.faqplatform.statistic.FeedbackTodoQuery;
import com.faqplatform.statistic.JdbcTokenQuotaGuard;
import com.faqplatform.statistic.PlatformUsageQuery;
import com.faqplatform.statistic.QaCallLogRecorder;
import com.faqplatform.statistic.QaStatAggregationJob;
import com.faqplatform.statistic.QaStatAggregator;
import com.faqplatform.statistic.QaStatOverview;
import com.faqplatform.statistic.QaStatTrend;
import com.faqplatform.statistic.TenantUsageQuery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 统计模块自动装配，仅在存在 JdbcTemplate 时启用。
 * <p>日聚合默认开启，可用 {@code faq.stat.aggregation.enabled=false} 关闭（例如只在单个实例上跑）。</p>
 * <p>埋点落库走独立线程池：问答主链路不应因为一次 INSERT 变慢或数据库抖动而被拖住。
 * 队列满时丢弃并告警——埋点丢一条可以接受，阻塞用户请求不行。</p>
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@EnableScheduling
@EnableAsync
public class StatisticAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(StatisticAutoConfiguration.class);

    @Bean(name = "qaEventListener")
    @ConditionalOnMissingBean(name = "qaEventListener")
    public ThreadPoolTaskExecutor qaEventListener() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(2000);
        executor.setThreadNamePrefix("qa-event-");
        // 埋点在线程池里执行，traceId 必须从请求线程带过来，否则落库日志对不上请求
        executor.setTaskDecorator(new TraceTaskDecorator());
        executor.setRejectedExecutionHandler((task, pool) ->
                log.warn("问答埋点队列已满（容量 {}），丢弃该次事件", pool.getQueue().size()));
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(5);
        executor.initialize();
        return executor;
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public QaCallLogRecorder qaCallLogRecorder(JdbcTemplate jdbcTemplate) {
        return new QaCallLogRecorder(jdbcTemplate);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public AuditLogRecorder auditLogRecorder(JdbcTemplate jdbcTemplate) {
        return new AuditLogRecorder(jdbcTemplate);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public AuditLogQuery auditLogQuery(JdbcTemplate jdbcTemplate) {
        return new AuditLogQuery(jdbcTemplate);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public QaStatOverview qaStatOverview(JdbcTemplate jdbcTemplate) {
        return new QaStatOverview(jdbcTemplate);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public QaStatTrend qaStatTrend(JdbcTemplate jdbcTemplate) {
        return new QaStatTrend(jdbcTemplate);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public TenantUsageQuery tenantUsageQuery(JdbcTemplate jdbcTemplate, QaStatTrend qaStatTrend) {
        return new TenantUsageQuery(jdbcTemplate, qaStatTrend);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public FeedbackTodoQuery feedbackTodoQuery(JdbcTemplate jdbcTemplate) {
        return new FeedbackTodoQuery(jdbcTemplate);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public PlatformUsageQuery platformUsageQuery(JdbcTemplate jdbcTemplate) {
        return new PlatformUsageQuery(jdbcTemplate);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public JdbcTokenQuotaGuard tokenQuotaGuard(JdbcTemplate jdbcTemplate) {
        return new JdbcTokenQuotaGuard(jdbcTemplate);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public CallLogQuery callLogQuery(JdbcTemplate jdbcTemplate) {
        return new CallLogQuery(jdbcTemplate);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public QaStatAggregator qaStatAggregator(JdbcTemplate jdbcTemplate) {
        return new QaStatAggregator(jdbcTemplate);
    }

    @Bean
    @ConditionalOnBean(QaStatAggregator.class)
    @ConditionalOnProperty(prefix = "faq.stat.aggregation", name = "enabled", matchIfMissing = true)
    public QaStatAggregationJob qaStatAggregationJob(
            QaStatAggregator aggregator, @Value("${faq.stat.aggregation.backfill-days:2}") int backfillDays) {
        return new QaStatAggregationJob(aggregator, backfillDays);
    }
}
