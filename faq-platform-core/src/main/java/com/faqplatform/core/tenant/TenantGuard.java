package com.faqplatform.core.tenant;

/**
 * 租户守卫：校验租户存在、启用、未过期，并暴露配额。
 * <p>由租户模块基于数据库实现，供接入层（管理端 / 开放接口）与业务写入前置校验使用；
 * 其他模块只依赖本接口，不直接读 tenant 表。</p>
 */
public interface TenantGuard {

    /**
     * 校验租户可用，返回租户策略。
     *
     * @throws com.faqplatform.core.exception.BizException 租户不存在 / 已禁用 / 已过期
     */
    TenantPolicy requireActive(Long tenantId);

    /**
     * @param tenantId 租户 ID
     * @param code     租户编码
     * @param maxFaq   FAQ 条数上限
     * @param maxQps   每秒请求上限
     */
    record TenantPolicy(Long tenantId, String code, int maxFaq, int maxQps) {
    }
}
