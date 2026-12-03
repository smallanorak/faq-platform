package com.faqplatform.core.event;

import com.faqplatform.core.model.AnswerResult;

/**
 * 一次问答完成事件。统计模块落库，避免业务线程被埋点拖慢。
 */
public record AnswerCompletedEvent(
        Long tenantId,
        String appId,
        String question,
        AnswerResult result) {
}
