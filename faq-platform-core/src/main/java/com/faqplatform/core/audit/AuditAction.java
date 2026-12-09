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
    /** 批量状态流转（一次提交多条） */
    FAQ_BATCH_STATUS,
    /** 批量打标签汇总 */
    FAQ_BATCH_TAG,
    /** 单条标签调整（批量打标签时逐条记录） */
    FAQ_TAG_UPDATE,
    CATEGORY_CREATE,
    CATEGORY_UPDATE,
    CATEGORY_DELETE,
    /** 平台端签发接入方凭据 */
    APP_CREATE,
    /** 平台端修改接入应用或轮换密钥 */
    APP_UPDATE,
    /** 平台端删除接入应用 */
    APP_DELETE,
    /** 租户新建 WebHook 订阅 */
    WEBHOOK_CREATE,
    /** 租户修改 / 启停 WebHook 订阅 */
    WEBHOOK_UPDATE,
    /** 租户删除 WebHook 订阅 */
    WEBHOOK_DELETE,
    /** 手工重投一条失败的投递记录 */
    WEBHOOK_RETRY,
    /** 平台端签发管理端令牌 */
    TOKEN_CREATE,
    /** 平台端修改 / 启停 / 轮换管理端令牌 */
    TOKEN_UPDATE,
    /** 平台端吊销管理端令牌 */
    TOKEN_DELETE,
    /** 租户新建场景话术 */
    PHRASE_CREATE,
    /** 租户修改 / 启停场景话术 */
    PHRASE_UPDATE,
    /** 租户删除场景话术 */
    PHRASE_DELETE,
    /** 一键套用通用话术模板（汇总一条，逐条创建另记 PHRASE_CREATE） */
    PHRASE_TEMPLATE_APPLY,
    /** 租户按 CSV 批量导入场景话术（汇总一条，逐条创建/更新另记 PHRASE_CREATE / PHRASE_UPDATE） */
    PHRASE_IMPORT,
    /** 租户新建闲聊问答 */
    CHITCHAT_CREATE,
    /** 租户修改 / 启停闲聊问答 */
    CHITCHAT_UPDATE,
    /** 租户删除闲聊问答 */
    CHITCHAT_DELETE,
    /** 租户设置 FAQ 关联问题 */
    FAQ_RELATED_UPDATE,
    /** 租户导入文档生成 FAQ 草稿（汇总一条） */
    FAQ_DOC_IMPORT,
    /** 租户确认文档拆解结果并入库为 FAQ 草稿 */
    FAQ_DOC_COMMIT,
    /** 平台端以只读方式查看某个租户的 FAQ 内容（列表或详情），用于排障与内容审计 */
    PLATFORM_VIEW_FAQ,
    /** 平台端调整租户计费账户：授信、消费上限或启停 */
    PLATFORM_BILLING_UPDATE,
    /** 平台端发起退款（含幂等重放） */
    REFUND_CREATE,
    /** 渠道确认退款成功，等待本地回退 */
    REFUND_CHANNEL_SUCCESS,
    /** 渠道成功但本地回退失败，保留预留等待补偿 */
    REFUND_LOCAL_FAIL,
    /** 自动或人工重试退款 */
    REFUND_RETRY,
    /** 退款转人工复核或人工确认失败 */
    REFUND_MANUAL_REVIEW;

    /** 解析查询参数里的动作；空值返回 null，非法值 400。 */
    public static AuditAction parse(String raw, String field) {
        return EnumParams.parse(AuditAction.class, raw, field);
    }
}
