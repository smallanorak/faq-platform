package com.faqplatform.core.event;

/**
 * 业务操作审计事件。FAQ 增删改、发布、回滚、导入等操作发布该事件，
 * 由统计/审计模块落库，业务层不直接依赖审计存储。
 *
 * @param tenantId 租户
 * @param action   动作，如 FAQ_PUBLISH / FAQ_IMPORT / FAQ_ROLLBACK
 * @param target   操作对象，如 faq:12
 * @param detail   详情（已脱敏的摘要）
 * @param operator 操作人标识，当前管理端为令牌角色或租户编码
 */
public record FaqAuditEvent(
        Long tenantId,
        String action,
        String target,
        String detail,
        String operator) {
}
