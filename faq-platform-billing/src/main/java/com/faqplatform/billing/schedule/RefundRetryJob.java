package com.faqplatform.billing.schedule;

import com.faqplatform.billing.service.RefundService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 退款补偿：扫描未完成的退款单，先查渠道再决定回退或继续等待。
 *
 * <p>CHANNEL_SUCCESS 只补本地，绝不再次调用渠道退款；UNKNOWN/PENDING 先查询退款状态。</p>
 */
public class RefundRetryJob {

    private static final Logger log = LoggerFactory.getLogger(RefundRetryJob.class);

    private final RefundService refundService;

    public RefundRetryJob(RefundService refundService) {
        this.refundService = refundService;
    }

    @Scheduled(
            fixedDelayString = "${faq.billing.refund-retry-ms:30000}",
            initialDelayString = "${faq.billing.refund-retry-initial-delay-ms:30000}")
    public void run() {
        int done = refundService.retryDue(50);
        if (done > 0) {
            log.info("退款补偿本轮处理 {} 笔", done);
        }
    }
}
