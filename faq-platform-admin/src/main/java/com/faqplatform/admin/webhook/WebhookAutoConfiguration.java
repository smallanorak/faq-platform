package com.faqplatform.admin.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.faqplatform.core.crypto.SecretCipher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 *
 * <p>签名密钥与接入凭据共用主密钥 {@code faq.openapi.secret-key}（{@code FAQ_APP_SECRET_KEY}）：
 * 配了就走 AES-256-GCM 密文入库，没配就明文入库并告警；密钥格式写错在启动阶段就抛，
 * 不等第一次投递才发现。</p>
 */
@Configuration(proxyBeanMethods = false)
public class WebhookAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(WebhookAutoConfiguration.class);

    @Bean
    public WebhookService webhookService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                         ApplicationEventPublisher eventPublisher,
                                         @Value("${faq.webhook.max-attempts:5}") int maxAttempts,
                                         @Value("${faq.webhook.timeout-seconds:5}") int timeoutSeconds,
                                         @Value("${faq.openapi.secret-key:}") String secretKey) {
        SecretCipher cipher = resolveCipher(secretKey);
        if (cipher == null) {
            log.warn("未配置 faq.openapi.secret-key（FAQ_APP_SECRET_KEY），WebHook 签名密钥将以明文入库");
        }
        return new WebhookService(jdbcTemplate, objectMapper, eventPublisher, maxAttempts, timeoutSeconds, cipher);
    }

    /** 主密钥解析：未配置返回 null；配置了但格式不对直接启动失败。 */
    private SecretCipher resolveCipher(String secretKey) {
        try {
            return SecretCipher.fromHex(secretKey).orElse(null);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException(ex.getMessage() + "；生成方式：openssl rand -hex 32", ex);
        }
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
