package com.faqplatform.billing.schedule;

import com.faqplatform.billing.service.BillingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 自动续订：到期前若干天扫开启 auto_renew 的付费订阅，余额足够就扣月费并延长一个月。
 *
 * <p>余额不足只告警，不自动关闭开关：用户充值后下一轮会继续尝试。</p>
 */
public class BillingAutoRenewJob {

    private static final Logger log = LoggerFactory.getLogger(BillingAutoRenewJob.class);

    private final BillingService billingService;
    private final int aheadDays;
    private final boolean enabled;

    public BillingAutoRenewJob(BillingService billingService, int aheadDays, boolean enabled) {
        this.billingService = billingService;
        this.aheadDays = Math.max(aheadDays, 1);
        this.enabled = enabled;
    }

    @Scheduled(cron = "${faq.billing.auto-renew-cron:0 15 2 * * ?}")
    public void run() {
        if (!enabled) {
            return;
        }
        try {
            int renewed = billingService.autoRenewDue(aheadDays, 200);
            log.info("自动续订完成：提前 {} 天扫描，成功 {} 个", aheadDays, renewed);
        } catch (RuntimeException e) {
            log.error("自动续订任务失败", e);
        }
    }
}
