package com.faqplatform.openapi.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 多轮对话请求体。
 *
 * <p>与 {@link AskRequest} 的差别只有两点：{@code sessionId} 必填（历史按
 * {@code tenantId + sessionId} 落库），且受租户接入模式约束（{@code FAQ} 模式不开放）。</p>
 *
 * @param question  用户问题
 * @param sessionId 会话标识，1–64 位，字符集 {@code [A-Za-z0-9._:-]}
 * @param topK      期望召回条数，缺省取平台配置
 */
public record ChatRequest(
        @NotBlank(message = "不能为空") @Size(max = 500, message = "长度不能超过 500") String question,
        @NotBlank(message = "不能为空")
                @Size(max = 64, message = "长度不能超过 64")
                @Pattern(regexp = "[A-Za-z0-9._:-]+", message = "只能包含字母、数字、点、下划线、冒号和短横线")
                String sessionId,
        Integer topK) {}
