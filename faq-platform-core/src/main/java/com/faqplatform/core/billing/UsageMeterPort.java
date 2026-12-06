package com.faqplatform.core.billing;

/**
 * 计费计量端口。开放接口在返回答案前同步调用，保证“答了必记账”；
 * 统计埋点仍可异步，用于报表与诊断，不能作为计费唯一来源。
 *
 * <p>放在 core 是为了让 openapi 不反向依赖 billing 模块；实现由 billing 模块提供。</p>
 */
public interface UsageMeterPort {

    /**
     * 生成前预授权。实现按当前套餐估算一次调用的最大成本并占用额度；
     * 返回 false 表示可用额度不足，调用方应拒绝生成。
     *
     * @param tenantId 租户 ID
     * @param traceId  链路 ID，与计量事件共用幂等键
     */
    boolean tryReserve(long tenantId, String traceId);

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
