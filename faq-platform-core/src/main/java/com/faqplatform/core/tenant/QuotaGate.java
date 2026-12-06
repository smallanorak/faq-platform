package com.faqplatform.core.tenant;

/**
 * 额度闸门：把「该租户还有没有生成额度」从计费实现里抽出来，内核只认布尔结果。
 *
 * <p>与 {@link GenerationGate} 的区别：模式闸门回答「这个租户要不要生成」，
 * 额度闸门回答「还能不能生成」。两者是「与」的关系，任一为 false 都会落到兜底答案，
 * 但 FAQ 召回不受影响。</p>
 *
 * <p>实现方在取数异常时必须放行（返回 true），避免计费库抖动把全站问答打成兜底。</p>
 */
@FunctionalInterface
public interface QuotaGate {

    /** 没有计费实现时的默认值。 */
    QuotaGate UNLIMITED = tenantId -> true;

    /** @param tenantId 租户 ID；为 null 时按放行处理 */
    boolean allowGeneration(Long tenantId);
}
