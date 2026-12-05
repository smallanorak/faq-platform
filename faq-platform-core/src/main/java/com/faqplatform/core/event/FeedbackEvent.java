package com.faqplatform.core.event;

/**
 * 用户反馈事件（有用 / 没用），负反馈进入待优化列表。
 *
 * @param faqId 本次回答命中的 FAQ，未命中时为 null，用于把负反馈归集到具体条目
 */
public record FeedbackEvent(
        Long tenantId,
        String appId,
        String traceId,
        Long faqId,
        boolean useful,
        String remark) {
}
