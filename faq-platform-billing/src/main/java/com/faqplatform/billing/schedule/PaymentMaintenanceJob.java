package com.faqplatform.billing.schedule;

import com.faqplatform.billing.service.PaymentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 支付运维任务：回调丢失补偿与每日对账。
 *
 * <p>补偿每 2 分钟扫一次「创建超过 5 分钟仍 PENDING」的订单，主动查单；
 * 同时把已过期订单置 CLOSED，避免用户扫到死码。对账只统计不补账，
 * 差异交给运维按单号核，自动补账写错方向比漏账更难收拾。</p>
 */
public class PaymentMaintenanceJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentMaintenanceJob.class);

    private final PaymentService paymentService;

    public PaymentMaintenanceJob(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @Scheduled(
            fixedDelayString = "${faq.billing.pending-sync-interval-ms:120000}",
            initialDelayString = "${faq.billing.pending-sync-initial-delay-ms:60000}")
    public void compensate() {
        paymentService.syncStalePending(5, 50);
        paymentService.closeExpired();
    }

    @Scheduled(cron = "${faq.billing.reconcile-cron:0 0 3 * * ?}")
    public void reconcile() {
        PaymentService.ReconcileReport report = paymentService.reconcile();
        if (report.healthy()) {
            log.info("支付对账通过：订单与流水一致");
            return;
        }
        log.warn(
                "支付对账发现差异：充值缺流水 {} 笔，订阅缺流水 {} 笔，流水无订单 {} 笔，过期未关单 {} 笔",
                report.rechargeMissingLedger(),
                report.subscribeMissingLedger(),
                report.ledgerWithoutOrder(),
                report.expiredPending());
    }
}
