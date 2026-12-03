package com.faqplatform.statistic.config;

import com.faqplatform.statistic.QaCallLogRecorder;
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
}
