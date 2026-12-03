package com.faqplatform.faq.config;

import com.faqplatform.core.repository.FaqStore;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.faq.repository.JdbcFaqStore;
import com.faqplatform.faq.service.FaqService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

/**
 * FAQ 模块自动装配：仅在存在数据源时生效，便于 starter 场景按需引入。
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
public class FaqAutoConfiguration {

    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public JdbcTemplate faqJdbcTemplate(DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public FaqStore faqStore(JdbcTemplate jdbcTemplate) {
        return new JdbcFaqStore(jdbcTemplate);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public FaqService faqService(JdbcTemplate jdbcTemplate, ApplicationEventPublisher eventPublisher,
                                 ObjectProvider<TenantGuard> tenantGuard) {
        return new FaqService(jdbcTemplate, eventPublisher, tenantGuard.getIfAvailable());
    }
}
