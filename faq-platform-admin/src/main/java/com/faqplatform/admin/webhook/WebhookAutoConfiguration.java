package com.faqplatform.admin.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * WebHook 装配。
 *
 * <p>订阅接口与投递服务始终注册（关闭开关后仍能查看/维护订阅），
 * 只有事件监听与投递任务受 {@code faq.webhook.enabled} 控制——关掉即「只记录不投递」，
 * 适合本地或压测环境。</p>
 */
@Configuration(proxyBeanMethods = false)
public class WebhookAutoConfiguration {

    @Bean
    public WebhookService webhookService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                         ApplicationEventPublisher eventPublisher,
                                         @Value("${faq.webhook.max-attempts:5}") int maxAttempts,
                                         @Value("${faq.webhook.timeout-seconds:5}") int timeoutSeconds) {
        return new WebhookService(jdbcTemplate, objectMapper, eventPublisher, maxAttempts, timeoutSeconds);
    }

    @Bean
    @ConditionalOnProperty(name = "faq.webhook.enabled", havingValue = "true", matchIfMissing = true)
    public WebhookEventListener webhookEventListener(WebhookService webhookService) {
        return new WebhookEventListener(webhookService);
    }

    @Bean
    @ConditionalOnProperty(name = "faq.webhook.enabled", havingValue = "true", matchIfMissing = true)
    public WebhookDeliveryJob webhookDeliveryJob(WebhookService webhookService) {
        return new WebhookDeliveryJob(webhookService);
    }
}
