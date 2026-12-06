package com.faqplatform.billing.schedule;

import com.faqplatform.billing.service.BillingNoticeService;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 每日计费提醒：到期、逾期、支付失败写站内通知，不直接扣款或停服。
 */
public class BillingDunningJob {

    private final BillingNoticeService noticeService;

    public BillingDunningJob(BillingNoticeService noticeService) {
        this.noticeService = noticeService;
    }

    @Scheduled(cron = "${faq.billing.dunning-cron:0 20 4 * * ?}")
    public void run() {
        noticeService.scan();
    }
}
