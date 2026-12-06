package com.faqplatform.billing.schedule;

import com.faqplatform.billing.service.PaymentReconcileService;
import java.time.LocalDate;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 每日渠道对账：扫描最近两天非人工/沙箱订单，差异落表，不自动补账。
 */
public class PaymentReconcileJob {

    private final PaymentReconcileService reconcileService;

    public PaymentReconcileJob(PaymentReconcileService reconcileService) {
        this.reconcileService = reconcileService;
    }

    @Scheduled(cron = "${faq.billing.channel-reconcile-cron:0 30 3 * * ?}")
    public void run() {
        LocalDate today = LocalDate.now();
        reconcileService.reconcile(today.minusDays(1), today, 300);
    }
}
