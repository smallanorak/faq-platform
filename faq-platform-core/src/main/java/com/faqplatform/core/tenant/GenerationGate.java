package com.faqplatform.core.tenant;

/**
 * 生成能力闸门：由租户模块按接入模式实现，编排器在决定是否调用模型前问一次。
 *
 * <p>放在 core 而不是直接在 Pipeline 里读 tenant.mode：内核不认识「模式」这个业务概念，
 * 只认识「这个租户现在能不能生成」。没有实现时按放行处理，保持默认装配行为不变。</p>
 */
public interface GenerationGate {

    /** 闸门恒开：未装配任何实现时的默认值。 */
    GenerationGate ALWAYS = tenantId -> true;

    /**
     * @param tenantId 租户 ID，可能为 null（此时由调用方先行拒绝）
     * @return true 允许走生成与闲聊；false 只走召回与兜底
     */
    boolean allowGeneration(Long tenantId);
}
