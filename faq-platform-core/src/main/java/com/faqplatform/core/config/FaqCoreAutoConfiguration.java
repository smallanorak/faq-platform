package com.faqplatform.core.config;

import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.pipeline.AnswerPipeline;
import com.faqplatform.core.pipeline.PipelineProperties;
import com.faqplatform.core.pipeline.PluginRegistry;
import com.faqplatform.core.spi.FallbackPhraseResolver;
import com.faqplatform.core.spi.FaqPlugin;
import com.faqplatform.core.spi.SessionTurnStore;
import com.faqplatform.core.spi.SystemPromptStore;
import com.faqplatform.core.spi.TokenQuotaGuard;
import com.faqplatform.core.tenant.GenerationGate;
import com.faqplatform.core.web.GlobalExceptionHandler;
import com.faqplatform.core.web.TraceIdFilter;
import jakarta.servlet.Filter;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;

/**
 * 内核自动装配：插件注册表、编排器、全局异常处理。
 * <p>插件缺失不阻断启动，Pipeline 自动降级。</p>
 */
@AutoConfiguration
@EnableConfigurationProperties(PipelineProperties.class)
public class FaqCoreAutoConfiguration {

    /**
     * 敏感字段主密钥：租户模型 Key、WebHook 与支付渠道密钥共用。
     *
     * <p>未配置时返回 null（Spring 注册为 NullBean），依赖方按「没有主密钥」明确报错，
     * 而不是让保存流程看起来成功。生产环境启动门禁会要求该配置存在。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public SecretCipher secretCipher(
            @Value("${faq.openapi.secret-key:}") String secretKey,
            @Value("${faq.openapi.secret-key-previous:}") String previousKey) {
        SecretCipher current = SecretCipher.fromHex(secretKey).orElse(null);
        if (current == null) {
            return null;
        }
        return SecretCipher.fromHex(previousKey).map(current::withPrevious).orElse(current);
    }

    @Bean
    @ConditionalOnMissingBean
    public PluginRegistry pluginRegistry(List<FaqPlugin> plugins) {
        return new PluginRegistry(plugins);
    }

    @Bean
    @ConditionalOnMissingBean
    public AnswerPipeline answerPipeline(
            PluginRegistry pluginRegistry,
            PipelineProperties properties,
            ObjectProvider<FallbackPhraseResolver> fallbackPhraseResolver,
            ObjectProvider<SessionTurnStore> sessionTurnStore,
            ObjectProvider<SystemPromptStore> systemPromptStore,
            ObjectProvider<TokenQuotaGuard> tokenQuotaGuard,
            ObjectProvider<GenerationGate> generationGate) {
        // 没有业务模块提供实现时 getIfAvailable 返回 null：编排器回落全局兜底话术，按单轮处理
        return new AnswerPipeline(
                pluginRegistry,
                properties,
                fallbackPhraseResolver.getIfAvailable(),
                sessionTurnStore.getIfAvailable(),
                systemPromptStore.getIfAvailable(),
                tokenQuotaGuard.getIfAvailable(),
                generationGate.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestControllerAdvice")
    public GlobalExceptionHandler globalExceptionHandler() {
        return new GlobalExceptionHandler();
    }

    /**
     * 链路标识过滤器：order -100，排在租户（0）与各鉴权/签名过滤器之前。
     * 只负责 MDC 与响应头，不参与任何身份判定。
     */
    @Bean
    @ConditionalOnMissingBean(name = "traceIdFilter")
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<Filter> traceIdFilter() {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(new TraceIdFilter());
        registration.addUrlPatterns("/*");
        registration.setName("traceIdFilter");
        registration.setOrder(-100);
        return registration;
    }
}
