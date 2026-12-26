package com.faqplatform.core.billing;

/**
 * 计费计量端口。开放接口在返回答案前同步调用，保证“答了必记账”；
 * 统计埋点仍可异步，用于报表与诊断，不能作为计费唯一来源。
 *
 * <p>放在 core 是为了让 openapi 不反向依赖 billing 模块；实现由 billing 模块提供。</p>
 */
public interface UsageMeterPort {

    /**
     * 生成前预授权。实现按当前套餐估算一次调用的最大成本并占用额度。
     *
     * <p>返回值区分「套餐额度已用尽」与「余额不足」：免费档是硬上限、余额再多也不能继续用，
     * 付费档超额才需要余额兜底，调用方据此返回不同的错误码，避免把硬上限说成欠费。</p>
     *
     * @param tenantId 租户 ID
     * @param traceId  链路 ID，与计量事件共用幂等键
     */
    ReserveOutcome reserve(long tenantId, String traceId);

    /** 预授权结果。 */
    enum ReserveOutcome {
        /** 允许生成。 */
        ALLOWED,
        /** 套餐内含额度已用尽，且当前套餐没有可买的超额（免费档），只能升级套餐。 */
        QUOTA_EXCEEDED,
        /** 超额部分需要余额兜底，但可用额度不足。 */
        BALANCE_INSUFFICIENT
    }

    /**
     * 记录一次问答计费事件。实现必须按 {@code tenantId + traceId} 幂等。
     *
     * @param event 计量事件
     */
    void record(UsageEvent event);

    /**
     * @param tenantId          租户 ID
     * @param traceId           链路 ID，作为幂等键
     * @param calls             计费调用数，REJECTED 为 0
     * @param promptTokens      输入 token
     * @param completionTokens  输出 token
     * @param source            答案来源
     */
    record UsageEvent(
            long tenantId, String traceId, long calls, long promptTokens, long completionTokens, String source) {}
}
