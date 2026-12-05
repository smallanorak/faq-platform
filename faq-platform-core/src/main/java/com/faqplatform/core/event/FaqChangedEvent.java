package com.faqplatform.core.event;

/**
 * FAQ 变更事件。召回插件监听该事件做索引刷新，避免业务层直接依赖插件。
 *
 * @param tenantId 租户 ID
 * @param faqId    FAQ 主键
 * @param type     变更类型
 */
public record FaqChangedEvent(Long tenantId, Long faqId, ChangeType type) {

    public enum ChangeType {
        CREATED,
        UPDATED,
        PUBLISHED,
        OFFLINE,
        DELETED
    }
}
