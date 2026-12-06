package com.faqplatform.filter.sensitive;

import java.util.List;

/**
 * 租户生效敏感词读取口：平台模板（tenant_id=0）∪ 租户词 − 租户白名单。
 *
 * <p>组合逻辑放在存储实现里（一条 SQL 之外再按 action=ALLOW 过滤白名单），
 * 过滤器只负责匹配，不认识表结构。</p>
 */
public interface SensitiveWordStore {

    /** 返回该租户当前生效的词；租户为 null 时只返回平台模板。 */
    List<SensitiveWordEntry> effective(Long tenantId);
}
