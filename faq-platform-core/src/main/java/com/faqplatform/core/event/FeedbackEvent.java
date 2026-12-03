package com.faqplatform.core.event;

/**
 * 用户反馈事件（有用 / 没用），负反馈进入待优化闭环。
 */
public record FeedbackEvent(
        Long tenantId,
        String appId,
        String traceId,
        boolean useful,
        String remark) {
}
