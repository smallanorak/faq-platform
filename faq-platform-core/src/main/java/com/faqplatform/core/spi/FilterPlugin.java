package com.faqplatform.core.spi;

import com.faqplatform.core.model.FilterDecision;

/**
 * 内容过滤插件：敏感词、黑白名单、内容安全等。任一插件拒绝即短路。
 */
public interface FilterPlugin extends FaqPlugin {

    FilterDecision check(Long tenantId, String text);
}
