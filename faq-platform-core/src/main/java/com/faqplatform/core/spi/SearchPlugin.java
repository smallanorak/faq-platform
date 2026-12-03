package com.faqplatform.core.spi;

import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;

import java.util.List;

/**
 * 召回插件。实现方按租户隔离索引/数据，禁止跨租户召回。
 */
public interface SearchPlugin extends FaqPlugin {

    /** 当前请求是否由本插件处理；混合召回可返回 true 与其他插件并行。 */
    default boolean supports(SearchRequest request) {
        return true;
    }

    /** 返回按分数倒序的候选列表，最多 request.topK() 条。 */
    List<FaqHit> search(SearchRequest request);
}
