package com.faqplatform.openapi.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 问答请求体。
 *
 * @param question  用户问题
 * @param topK      期望召回条数，缺省取平台配置
 * @param sessionId 会话标识，便于上层业务串联多轮
 */
public record AskRequest(
        @NotBlank(message = "不能为空")
        @Size(max = 500, message = "长度不能超过 500")
        String question,
        Integer topK,
        String sessionId) {
}
