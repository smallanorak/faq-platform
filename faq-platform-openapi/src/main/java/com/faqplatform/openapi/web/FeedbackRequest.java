package com.faqplatform.openapi.web;

import jakarta.validation.constraints.NotNull;

/**
 * 反馈请求体：用户对某次回答评价「有用 / 没用」，负反馈进入待优化列表。
 */
public record FeedbackRequest(
        String traceId,
        Long faqId,
        @NotNull(message = "不能为空") Boolean useful,
        String remark) {
}
