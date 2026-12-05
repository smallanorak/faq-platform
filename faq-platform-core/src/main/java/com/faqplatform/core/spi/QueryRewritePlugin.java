package com.faqplatform.core.spi;

import com.faqplatform.core.model.LlmTurn;
import java.util.List;

/**
 * 多轮改写插件。把含指代、省略的当前问题，结合会话历史改写成更完整的查询语句。
 * <p>返回 null 或空串表示不改写，Pipeline 沿用原问题；任何异常都应降级为不改写。</p>
 */
public interface QueryRewritePlugin extends FaqPlugin {

    String rewrite(long tenantId, String question, List<LlmTurn> history);
}
