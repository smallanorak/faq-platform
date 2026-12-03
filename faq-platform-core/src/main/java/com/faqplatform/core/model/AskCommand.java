package com.faqplatform.core.model;

/**
 * 问答命令，由接入层组装后交给 Pipeline。
 *
 * @param tenantId 租户 ID
 * @param appId    接入应用标识（业务 appId）
 * @param question 用户问题
 * @param topK     期望召回条数
 * @param sessionId 会话标识
 * @param traceId  链路 ID
 */
public record AskCommand(
        Long tenantId,
        String appId,
        String question,
        Integer topK,
        String sessionId,
        String traceId) {
}
