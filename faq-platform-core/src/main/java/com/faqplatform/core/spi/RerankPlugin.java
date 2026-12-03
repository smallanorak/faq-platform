package com.faqplatform.core.spi;

import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;

import java.util.List;

/**
 * 重排插件。输入召回结果，输出重排后的结果，不得改变条数上限。
 */
public interface RerankPlugin extends FaqPlugin {

    List<FaqHit> rerank(SearchRequest request, List<FaqHit> hits);
}
