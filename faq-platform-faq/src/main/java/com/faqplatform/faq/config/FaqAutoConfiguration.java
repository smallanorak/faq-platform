package com.faqplatform.faq.config;

import com.faqplatform.core.config.FaqCoreAutoConfiguration;
import com.faqplatform.core.pipeline.PluginRegistry;
import com.faqplatform.core.repository.FaqStore;
import com.faqplatform.core.spi.FallbackPhraseResolver;
import com.faqplatform.core.spi.SessionTurnStore;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.faq.repository.JdbcFaqStore;
import com.faqplatform.faq.repository.JdbcSessionTurnStore;
import com.faqplatform.faq.service.ChitchatService;
import com.faqplatform.faq.service.FaqBatchService;
import com.faqplatform.faq.service.FaqCategoryService;
import com.faqplatform.faq.service.FaqDocumentService;
import com.faqplatform.faq.service.FaqImportExportService;
import com.faqplatform.faq.service.FaqQueryService;
import com.faqplatform.faq.service.FaqService;
import com.faqplatform.faq.service.FaqVersionService;
import com.faqplatform.faq.service.TenantPhraseService;
import com.fasterxml.jackson.databind.ObjectMapper;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * FAQ 模块自动装配：仅在存在数据源时生效，便于 starter 场景按需引入。
 * <p>排在 core 之前，保证 {@code FallbackPhraseResolver} 先注册，
 * 编排器创建时能取到这个可选实现。</p>
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class, before = FaqCoreAutoConfiguration.class)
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
    public FaqCategoryService faqCategoryService(JdbcTemplate jdbcTemplate, ApplicationEventPublisher eventPublisher) {
        return new FaqCategoryService(jdbcTemplate, eventPublisher);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public FaqQueryService faqQueryService(JdbcTemplate jdbcTemplate) {
        return new FaqQueryService(jdbcTemplate);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public FaqService faqService(
            JdbcTemplate jdbcTemplate,
            ApplicationEventPublisher eventPublisher,
            ObjectProvider<TenantGuard> tenantGuard,
            FaqVersionService faqVersionService,
            FaqCategoryService faqCategoryService,
            ObjectProvider<ObjectMapper> objectMapper,
            FaqQueryService faqQueryService) {
        return new FaqService(
                jdbcTemplate,
                eventPublisher,
                tenantGuard.getIfAvailable(),
                faqVersionService,
                faqCategoryService,
                objectMapper.getIfAvailable(),
                faqQueryService);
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
    public FaqImportExportService faqImportExportService(
            FaqService faqService, ObjectProvider<TenantGuard> tenantGuard, ApplicationEventPublisher eventPublisher) {
        return new FaqImportExportService(faqService, tenantGuard.getIfAvailable(), eventPublisher);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public TenantPhraseService tenantPhraseService(
            JdbcTemplate jdbcTemplate, ApplicationEventPublisher eventPublisher) {
        return new TenantPhraseService(jdbcTemplate, eventPublisher);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public ChitchatService chitchatService(JdbcTemplate jdbcTemplate, ApplicationEventPublisher eventPublisher) {
        return new ChitchatService(jdbcTemplate, eventPublisher);
    }

    @Bean
    @ConditionalOnBean(FaqService.class)
    @ConditionalOnMissingBean
    public FaqDocumentService faqDocumentService(
            FaqService faqService,
            ObjectProvider<PluginRegistry> pluginRegistry,
            ApplicationEventPublisher eventPublisher) {
        return new FaqDocumentService(faqService, pluginRegistry, eventPublisher);
    }

    /**
     * 把场景话术服务暴露成 Pipeline 可见的 SPI。
     * <p>core 的编排器用 ObjectProvider 取，缺失时自动回落全局兜底话术。</p>
     */
    @Bean
    @ConditionalOnBean(TenantPhraseService.class)
    @ConditionalOnMissingBean
    public FallbackPhraseResolver fallbackPhraseResolver(TenantPhraseService tenantPhraseService) {
        return tenantPhraseService::resolveFallback;
    }

    /**
     * 会话轮次存储，供 Pipeline 做多轮上下文。
     * <p>缺少实现时编排器按单轮处理，问答本身不受影响。</p>
     */
    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public SessionTurnStore sessionTurnStore(JdbcTemplate jdbcTemplate) {
        return new JdbcSessionTurnStore(jdbcTemplate);
    }
}
