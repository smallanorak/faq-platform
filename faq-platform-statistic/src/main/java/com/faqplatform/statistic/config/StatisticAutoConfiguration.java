package com.faqplatform.statistic.config;

import com.faqplatform.statistic.AuditLogQuery;
import com.faqplatform.statistic.AuditLogRecorder;
import com.faqplatform.statistic.FeedbackTodoQuery;
import com.faqplatform.statistic.QaCallLogRecorder;
import com.faqplatform.statistic.QaStatOverview;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 统计模块自动装配，仅在存在 JdbcTemplate 时启用。
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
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
}
