package com.faqplatform.statistic.config;

import com.faqplatform.statistic.AuditLogQuery;
import com.faqplatform.statistic.AuditLogRecorder;
import com.faqplatform.statistic.FeedbackTodoQuery;
import com.faqplatform.statistic.QaCallLogRecorder;
import com.faqplatform.statistic.QaStatAggregationJob;
import com.faqplatform.statistic.QaStatAggregator;
import com.faqplatform.statistic.QaStatOverview;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 统计模块自动装配，仅在存在 JdbcTemplate 时启用。
 * <p>日聚合默认开启，可用 {@code faq.stat.aggregation.enabled=false} 关闭（例如只在单个实例上跑）。</p>
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@EnableScheduling
public class StatisticAutoConfiguration {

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
    public FeedbackTodoQuery feedbackTodoQuery(JdbcTemplate jdbcTemplate) {
        return new FeedbackTodoQuery(jdbcTemplate);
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
    public QaStatAggregationJob qaStatAggregationJob(QaStatAggregator aggregator,
                                                     @Value("${faq.stat.aggregation.backfill-days:2}") int backfillDays) {
        return new QaStatAggregationJob(aggregator, backfillDays);
    }
}
