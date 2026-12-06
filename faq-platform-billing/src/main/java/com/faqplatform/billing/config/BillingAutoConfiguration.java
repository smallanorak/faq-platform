package com.faqplatform.billing.config;

import com.faqplatform.billing.payment.ManualPaymentGateway;
import com.faqplatform.billing.payment.MockPaymentGateway;
import com.faqplatform.billing.schedule.BillGenerationJob;
import com.faqplatform.billing.service.BillingService;
import com.faqplatform.billing.service.PaymentService;
import com.faqplatform.core.spi.PaymentGateway;
import java.util.List;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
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
    @ConditionalOnMissingBean(name = "manualPaymentGateway")
    public PaymentGateway manualPaymentGateway() {
        return new ManualPaymentGateway();
    }

    @Bean
    @ConditionalOnMissingBean(name = "mockPaymentGateway")
    @ConditionalOnProperty(prefix = "faq.billing", name = "mock-enabled", matchIfMissing = true)
    public PaymentGateway mockPaymentGateway(BillingProperties properties) {
        return new MockPaymentGateway(properties.payBaseUrl());
    }

    @Bean
    @ConditionalOnMissingBean
    public PaymentService paymentService(
            JdbcTemplate jdbcTemplate,
            BillingService billingService,
            BillingProperties properties,
            List<PaymentGateway> gateways) {
        return new PaymentService(jdbcTemplate, billingService, properties, gateways);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "faq.billing", name = "bill-job-enabled", matchIfMissing = true)
    public BillGenerationJob billGenerationJob(BillingService billingService) {
        return new BillGenerationJob(billingService);
    }
}
