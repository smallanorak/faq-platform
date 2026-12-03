package com.faqplatform.faq.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.faqplatform.core.repository.FaqStore;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.faq.repository.JdbcFaqStore;
import com.faqplatform.faq.service.FaqBatchService;
import com.faqplatform.faq.service.FaqCategoryService;
import com.faqplatform.faq.service.FaqImportExportService;
import com.faqplatform.faq.service.FaqService;
import com.faqplatform.faq.service.FaqVersionService;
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
    public FaqVersionService faqVersionService(JdbcTemplate jdbcTemplate) {
        return new FaqVersionService(jdbcTemplate);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public FaqCategoryService faqCategoryService(JdbcTemplate jdbcTemplate,
                                                ApplicationEventPublisher eventPublisher) {
        return new FaqCategoryService(jdbcTemplate, eventPublisher);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public FaqService faqService(JdbcTemplate jdbcTemplate, ApplicationEventPublisher eventPublisher,
                                 ObjectProvider<TenantGuard> tenantGuard,
                                 FaqVersionService faqVersionService,
                                 FaqCategoryService faqCategoryService,
                                 ObjectProvider<ObjectMapper> objectMapper) {
        return new FaqService(jdbcTemplate, eventPublisher, tenantGuard.getIfAvailable(),
                faqVersionService, faqCategoryService, objectMapper.getIfAvailable());
    }

    @Bean
    @ConditionalOnBean(FaqService.class)
    @ConditionalOnMissingBean
    public FaqBatchService faqBatchService(FaqService faqService, ApplicationEventPublisher eventPublisher) {
        return new FaqBatchService(faqService, eventPublisher);
    }

    @Bean
    @ConditionalOnBean(FaqService.class)
    @ConditionalOnMissingBean
    public FaqImportExportService faqImportExportService(FaqService faqService,
                                                        ObjectProvider<TenantGuard> tenantGuard,
                                                        ApplicationEventPublisher eventPublisher) {
        return new FaqImportExportService(faqService, tenantGuard.getIfAvailable(), eventPublisher);
    }
}
