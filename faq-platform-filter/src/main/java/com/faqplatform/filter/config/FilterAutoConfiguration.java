package com.faqplatform.filter.config;

import com.faqplatform.filter.sensitive.JdbcSensitiveWordStore;
import com.faqplatform.filter.sensitive.SensitiveWordAdminService;
import com.faqplatform.filter.sensitive.SensitiveWordFilterPlugin;
import com.faqplatform.filter.sensitive.SensitiveWordProperties;
import com.faqplatform.filter.sensitive.SensitiveWordStore;
import java.time.Duration;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 过滤器模块自动装配。关闭开关后不注册任何过滤插件，Pipeline 自动跳过过滤步骤。
 *
 * <p>敏感词库需要数据源；没有数据源时退回「配置内联词 + 文件词」的老行为。</p>
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@EnableConfigurationProperties(SensitiveWordProperties.class)
@ConditionalOnProperty(prefix = "faq.filter.sensitive", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FilterAutoConfiguration {

    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public JdbcSensitiveWordStore sensitiveWordStore(
            DataSource dataSource, @Value("${faq.filter.sensitive.cache-ttl:30s}") Duration cacheTtl) {
        return new JdbcSensitiveWordStore(new JdbcTemplate(dataSource), cacheTtl);
    }

    @Bean
    @ConditionalOnBean(JdbcSensitiveWordStore.class)
    @ConditionalOnMissingBean
    public SensitiveWordAdminService sensitiveWordAdminService(
            DataSource dataSource, JdbcSensitiveWordStore store, ApplicationEventPublisher events) {
        return new SensitiveWordAdminService(new JdbcTemplate(dataSource), store, events);
    }

    @Bean
    @ConditionalOnMissingBean
    public SensitiveWordFilterPlugin sensitiveWordFilterPlugin(
            SensitiveWordProperties properties, ObjectProvider<SensitiveWordStore> store) {
        return new SensitiveWordFilterPlugin(
                properties.words(), properties.wordsFile(), store.getIfAvailable(), properties.piiMask());
    }
}
