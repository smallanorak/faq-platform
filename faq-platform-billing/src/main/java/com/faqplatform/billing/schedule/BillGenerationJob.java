package com.faqplatform.billing.schedule;

import com.faqplatform.billing.service.BillingService;
import java.time.YearMonth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 月结：每月 1 日 02:00 生成上月账单，避开日聚合任务（01:00 前后）与业务高峰。
 *
 * <p>重复执行安全：账单表按 (tenant_id, period) 唯一，已存在的不覆盖，方便人工重跑补漏。</p>
 */
public class BillGenerationJob {

    private static final Logger log = LoggerFactory.getLogger(BillGenerationJob.class);

    private final BillingService billingService;

    public BillGenerationJob(BillingService billingService) {
        this.billingService = billingService;
    }

    @Scheduled(cron = "${faq.billing.bill-cron:0 0 2 1 * ?}")
    public void run() {
        YearMonth period = YearMonth.now().minusMonths(1);
        try {
            int created = billingService.generateBills(period);
            log.info("月结账单生成完成：period={}，新增 {} 张", period, created);
        } catch (RuntimeException e) {
            log.error("月结账单生成失败：period={}", period, e);
        }
    }
}
