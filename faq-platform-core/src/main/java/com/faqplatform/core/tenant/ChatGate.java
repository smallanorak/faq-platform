package com.faqplatform.core.tenant;

/**
 * 对话入口闸门：决定租户能不能调用多轮对话接口（{@code /qa/chat}）。
 *
 * <p>与 {@link GenerationGate} 分开，是因为两者语义不同：生成闸门管「能不能调模型」，
 * 对话闸门管「能不能把平台当成聊天机器人挂出去」。{@code FAQ} 模式只做召回问答，
 * 即使配了自有模型，也不该被外部 agent 当成通用对话入口。</p>
 *
 * <p>没有实现时按放行处理，保持独立装配（不引入租户模块）时的默认行为不变。</p>
 */
public interface ChatGate {

    /** 闸门恒开：未装配任何实现时的默认值。 */
    ChatGate ALWAYS = tenantId -> true;

    /**
     * @param tenantId 租户 ID，可能为 null（调用方通常已先行拒绝）
     * @return true 允许使用对话入口
     */
    boolean allowChat(Long tenantId);
}
