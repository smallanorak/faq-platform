package com.faqplatform.billing.config;

import com.faqplatform.billing.payment.AlipayPaymentGateway;
import com.faqplatform.billing.payment.ManualPaymentGateway;
import com.faqplatform.billing.payment.MockPaymentGateway;
import com.faqplatform.billing.payment.WeChatPaymentGateway;
import com.faqplatform.billing.schedule.BillGenerationJob;
import com.faqplatform.billing.schedule.BillingAutoRenewJob;
import com.faqplatform.billing.schedule.BillingDunningJob;
import com.faqplatform.billing.schedule.PaymentMaintenanceJob;
import com.faqplatform.billing.schedule.PaymentReconcileJob;
import com.faqplatform.billing.schedule.RefundRetryJob;
import com.faqplatform.billing.schedule.SubscriptionExpiryJob;
import com.faqplatform.billing.schedule.TrialExpiryJob;
import com.faqplatform.billing.service.BillingMeterBackfillService;
import com.faqplatform.billing.service.BillingMeterService;
import com.faqplatform.billing.service.BillingNoticeService;
import com.faqplatform.billing.service.BillingQuotaGate;
import com.faqplatform.billing.service.BillingService;
import com.faqplatform.billing.service.PaymentChannelConfigService;
import com.faqplatform.billing.service.PaymentReconcileService;
import com.faqplatform.billing.service.PaymentService;
import com.faqplatform.billing.service.PlanAdminService;
import com.faqplatform.billing.service.RefundService;
import com.faqplatform.billing.service.RefundTxService;
import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.spi.PaymentGateway;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 计费模块装配：默认只开 MANUAL，沙箱通道需要显式允许。
 *
 * <p>真实微信/支付宝实现属于「换商户号即上线」的适配层，P0 先留出 SPI；
 * 没有实现时下单接口直接报「通道未接入」，不会产生脏订单。</p>
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@EnableConfigurationProperties(BillingProperties.class)
@ConditionalOnProperty(prefix = "faq.billing", name = "enabled", matchIfMissing = true)
public class BillingAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public BillingService billingService(JdbcTemplate jdbcTemplate) {
        return new BillingService(jdbcTemplate);
    }

    @Bean
    @ConditionalOnMissingBean
    public BillingMeterService billingMeterService(JdbcTemplate jdbcTemplate, BillingService billingService) {
        return new BillingMeterService(jdbcTemplate, billingService);
    }

    @Bean
    @ConditionalOnMissingBean
    public BillingMeterBackfillService billingMeterBackfillService(
            JdbcTemplate jdbcTemplate,
            BillingMeterService billingMeterService,
            @Value("${faq.billing.meter-cutover-at:}") String cutoverAt) {
        return new BillingMeterBackfillService(jdbcTemplate, billingMeterService, parseCutover(cutoverAt));
    }

    private static java.time.LocalDateTime parseCutover(String value) {
        if (value == null || value.isBlank()) {
            return java.time.LocalDate.now().atStartOfDay();
        }
        String normalized = value.trim();
        try {
            return java.time.LocalDateTime.parse(normalized);
        } catch (java.time.format.DateTimeParseException notDateTime) {
            return java.time.LocalDate.parse(normalized).atStartOfDay();
        }
    }

    @Bean
    @ConditionalOnMissingBean
    public PlanAdminService planAdminService(JdbcTemplate jdbcTemplate) {
        return new PlanAdminService(jdbcTemplate);
    }

    @Bean
    @ConditionalOnMissingBean(name = "manualPaymentGateway")
    public PaymentGateway manualPaymentGateway() {
        return new ManualPaymentGateway();
    }

    @Bean
    @ConditionalOnMissingBean(name = "mockPaymentGateway")
    @ConditionalOnProperty(prefix = "faq.billing", name = "mock-enabled", havingValue = "true")
    @Profile("!prod")
    public PaymentGateway mockPaymentGateway(BillingProperties properties) {
        return new MockPaymentGateway(properties.payBaseUrl());
    }

    /**
     * 渠道配置服务：密钥加密与接入凭据共用主密钥 {@code faq.openapi.secret-key}。
     *
     * <p>这里直接按配置构造，不依赖 openapi 模块是否暴露 {@code SecretCipher} Bean；
     * 未配置主密钥时列表仍可读、保存密钥会明确报错。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public PaymentChannelConfigService paymentChannelConfigService(
            JdbcTemplate jdbcTemplate,
            @Value("${faq.openapi.secret-key:}") String secretKey,
            @Value("${faq.openapi.secret-key-previous:}") String previousKey,
            BillingProperties properties) {
        SecretCipher cipher = SecretCipher.fromHex(secretKey)
                .map(current -> SecretCipher.fromHex(previousKey)
                        .map(current::withPrevious)
                        .orElse(current))
                .orElse(null);
        return new PaymentChannelConfigService(jdbcTemplate, cipher, properties.paymentEnv());
    }

    /** 微信/支付宝按行配置自检：没有启用行时 available=false，不出现在门户可选通道里。 */
    @Bean
    @ConditionalOnMissingBean(name = "weChatPaymentGateway")
    public PaymentGateway weChatPaymentGateway(PaymentChannelConfigService configs) {
        return new WeChatPaymentGateway(configs);
    }

    @Bean
    @ConditionalOnMissingBean(name = "alipayPaymentGateway")
    public PaymentGateway alipayPaymentGateway(PaymentChannelConfigService configs) {
        return new AlipayPaymentGateway(configs);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "faq.billing", name = "quota-gate-enabled", matchIfMissing = true)
    public BillingQuotaGate billingQuotaGate(BillingService billingService) {
        return new BillingQuotaGate(billingService);
    }

    @Bean
    @ConditionalOnMissingBean
    public RefundTxService refundTxService(JdbcTemplate jdbcTemplate, BillingService billingService) {
        return new RefundTxService(jdbcTemplate, billingService);
    }

    @Bean
    @ConditionalOnMissingBean
    public RefundService refundService(
            RefundTxService refundTxService,
            List<PaymentGateway> gateways,
            JdbcTemplate jdbcTemplate,
            ObjectProvider<MeterRegistry> meterRegistry,
            ApplicationEventPublisher eventPublisher) {
        return new RefundService(
                refundTxService, gateways, jdbcTemplate, meterRegistry.getIfAvailable(), eventPublisher);
    }

    @Bean
    @ConditionalOnMissingBean
    public PaymentService paymentService(
            JdbcTemplate jdbcTemplate,
            BillingService billingService,
            BillingProperties properties,
            List<PaymentGateway> gateways,
            RefundService refundService) {
        return new PaymentService(jdbcTemplate, billingService, properties, gateways, refundService);
    }

    @Bean
    @ConditionalOnMissingBean
    public PaymentReconcileService paymentReconcileService(JdbcTemplate jdbcTemplate, List<PaymentGateway> gateways) {
        return new PaymentReconcileService(jdbcTemplate, gateways);
    }

    @Bean
    @ConditionalOnMissingBean
    public BillingNoticeService billingNoticeService(JdbcTemplate jdbcTemplate) {
        return new BillingNoticeService(jdbcTemplate);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "faq.billing", name = "bill-job-enabled", matchIfMissing = true)
    public BillGenerationJob billGenerationJob(BillingService billingService) {
        return new BillGenerationJob(billingService);
    }

    /**
     * 试用降档默认不装配：试用档已下线，注册即 FREE 且无到期时间。
     * 需要兼容历史数据时可显式打开 {@code faq.billing.trial-expiry-enabled=true}。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "faq.billing", name = "trial-expiry-enabled", havingValue = "true")
    public TrialExpiryJob trialExpiryJob(
            JdbcTemplate jdbcTemplate,
            BillingService billingService,
            @Value("${faq.billing.trial-plan:TRIAL}") String trialPlan) {
        return new TrialExpiryJob(jdbcTemplate, billingService, trialPlan);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "faq.billing", name = "subscription-expiry-enabled", matchIfMissing = true)
    public SubscriptionExpiryJob subscriptionExpiryJob(
            JdbcTemplate jdbcTemplate,
            BillingService billingService,
            @Value("${faq.billing.grace-days:3}") int graceDays) {
        return new SubscriptionExpiryJob(jdbcTemplate, billingService, graceDays);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "faq.billing", name = "auto-renew-enabled", matchIfMissing = true)
    public BillingAutoRenewJob billingAutoRenewJob(
            BillingService billingService, @Value("${faq.billing.auto-renew-days:3}") int aheadDays) {
        return new BillingAutoRenewJob(billingService, aheadDays, true);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "faq.billing", name = "payment-job-enabled", matchIfMissing = true)
    public PaymentMaintenanceJob paymentMaintenanceJob(PaymentService paymentService) {
        return new PaymentMaintenanceJob(paymentService);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "faq.billing", name = "payment-job-enabled", matchIfMissing = true)
    public PaymentReconcileJob paymentReconcileJob(PaymentReconcileService reconcileService) {
        return new PaymentReconcileJob(reconcileService);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "faq.billing", name = "refund-retry-enabled", matchIfMissing = true)
    public RefundRetryJob refundRetryJob(RefundService refundService) {
        return new RefundRetryJob(refundService);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "faq.billing", name = "dunning-enabled", matchIfMissing = true)
    public BillingDunningJob billingDunningJob(BillingNoticeService noticeService) {
        return new BillingDunningJob(noticeService);
    }
}
