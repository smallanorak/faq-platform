package com.faqplatform.core.audit;

import com.faqplatform.core.web.EnumParams;

/**
 * 审计动作字典。写审计的一方与查审计的一方共用同一份枚举，避免两边字符串拼错。
 * <p>新增动作时先加这里，再在业务里引用 {@code AuditAction.XXX.name()}。</p>
 */
public enum AuditAction {

    FAQ_CREATE,
    FAQ_CREATE_PUBLISHED,
    FAQ_UPDATE,
    FAQ_PUBLISH,
    FAQ_OFFLINE,
    FAQ_SUBMIT,
    FAQ_REJECT,
    FAQ_ROLLBACK,
    FAQ_DELETE,
    FAQ_IMPORT,
    CATEGORY_CREATE,
    CATEGORY_UPDATE,
    CATEGORY_DELETE,
    /** 平台端签发接入方凭据 */
    APP_CREATE,
    /** 平台端修改接入应用或轮换密钥 */
    APP_UPDATE,
    /** 平台端删除接入应用 */
    APP_DELETE;

    /** 解析查询参数里的动作；空值返回 null，非法值 400。 */
    public static AuditAction parse(String raw, String field) {
        return EnumParams.parse(AuditAction.class, raw, field);
    }
}
