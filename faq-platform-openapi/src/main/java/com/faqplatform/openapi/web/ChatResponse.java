package com.faqplatform.openapi.web;

import com.faqplatform.core.model.AnswerResult;

/**
 * 多轮对话响应：在问答结果外带回 {@code sessionId}，便于客户端串下次提问。
 *
 * @param sessionId 本次会话标识，原样回传
 * @param answer    答案体，结构与 {@code /qa/ask} 的 {@code data} 完全一致
 */
public record ChatResponse(String sessionId, AnswerResult answer) {}
