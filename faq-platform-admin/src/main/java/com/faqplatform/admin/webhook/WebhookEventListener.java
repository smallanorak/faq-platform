package com.faqplatform.admin.webhook;

import com.faqplatform.core.event.FaqChangedEvent;
import com.faqplatform.core.event.FeedbackEvent;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 把业务事件翻译成 WebHook 事件入队。
 *
 * <p>用 {@code AFTER_COMMIT}：要么事务确实提交了再投，要么（没有事务的调用路径）
 * 由 {@code fallbackExecution} 兜底直接投，避免漏发。</p>
 */
public class WebhookEventListener {

    private final WebhookService webhookService;

    public WebhookEventListener(WebhookService webhookService) {
        this.webhookService = webhookService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFaqChanged(FaqChangedEvent event) {
        webhookService.publish(
                event.tenantId(),
                "faq." + event.type().name().toLowerCase(Locale.ROOT),
                Map.of("faqId", event.faqId(), "changeType", event.type().name()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFeedback(FeedbackEvent event) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("traceId", event.traceId());
        data.put("appId", event.appId());
        data.put("faqId", event.faqId());
        data.put("useful", event.useful());
        data.put("remark", event.remark());
        webhookService.publish(event.tenantId(), event.useful() ? "feedback.positive" : "feedback.negative", data);
    }
}
