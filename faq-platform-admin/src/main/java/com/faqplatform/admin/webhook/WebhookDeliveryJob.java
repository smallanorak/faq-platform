package com.faqplatform.admin.webhook;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 扫描到期投递。固定延迟（上一轮跑完再排下一轮），单轮最多 {@link WebhookService#BATCH_SIZE} 条，
 * 避免慢端点把调度线程拖死。
 */
public class WebhookDeliveryJob {

    private static final Logger log = LoggerFactory.getLogger(WebhookDeliveryJob.class);

    private final WebhookService webhookService;

    public WebhookDeliveryJob(WebhookService webhookService) {
        this.webhookService = webhookService;
    }

    @Scheduled(
            fixedDelayString = "${faq.webhook.retry-interval:PT15S}",
            initialDelayString = "${faq.webhook.initial-delay:PT20S}")
    public void run() {
        try {
            int handled = webhookService.deliverDue();
            if (handled > 0) {
                log.info("WebHook 投递本轮处理 {} 条", handled);
            }
        } catch (RuntimeException ex) {
            log.warn("WebHook 投递任务异常：{}", ex.getMessage());
        }
    }
}
