package com.faqplatform.core.spi;

import com.faqplatform.core.model.LlmTurn;

import java.util.List;

/**
 * 会话轮次存储：为多轮问答提供最近若干轮上下文。
 *
 * <p>由业务模块提供实现，Pipeline 通过可选注入使用；没有实现时按单轮处理，
 * 不影响问答本身。任何一次读写失败都只记录日志，不阻断回答。</p>
 */
public interface SessionTurnStore {

    /**
     * 取某会话最近 {@code limit} 轮，按时间正序返回（最早在前）。
     * 会话不存在或无历史时返回空列表，不返回 null。
     */
    List<LlmTurn> recentTurns(Long tenantId, String sessionId, int limit);

    /**
     * 追加一轮问答。实现应保证同一租户下按写入顺序可追溯，不需要保证并发严格有序。
     */
    void append(Long tenantId, String sessionId, String question, String answer, String source);
}
