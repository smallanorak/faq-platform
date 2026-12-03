package com.faqplatform.openapi.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.faqplatform.openapi.support.InMemoryNonceStore;
import com.faqplatform.openapi.support.NonceStore;
import com.faqplatform.openapi.web.OpenApiSignatureFilter;
import jakarta.servlet.Filter;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;

/**
 * 开放接口自动装配：签名过滤器在租户过滤器之后执行（order=10）。
 */
@AutoConfiguration(after = JacksonAutoConfiguration.class)
@EnableConfigurationProperties(OpenApiProperties.class)
public class OpenApiAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public NonceStore nonceStore() {
        return new InMemoryNonceStore();
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<Filter> openApiSignatureFilter(OpenApiProperties properties,
                                                                 NonceStore nonceStore,
                                                                 ObjectMapper objectMapper) {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new OpenApiSignatureFilter(properties, nonceStore, objectMapper));
        registration.addUrlPatterns("/openapi/*");
        registration.setName("openApiSignatureFilter");
        registration.setOrder(10);
        return registration;
    }
}
