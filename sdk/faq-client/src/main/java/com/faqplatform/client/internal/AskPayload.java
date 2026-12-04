package com.faqplatform.client.internal;

import com.faqplatform.client.Hit;

import java.util.List;

/**
 * {@code /openapi/v1/qa/ask} 的 {@code data} 部分。
 *
 * <p>内部实现细节，不属于公开 API。</p>
 *
 * @param source  {@code FAQ} / {@code GENERATED} / {@code FALLBACK} / {@code REJECTED}
 * @param answer  答案文本
 * @param hits    召回明细
 * @param traceId 追踪号（与外壳里的同名）
 * @param costMs  服务端耗时
 */
public record AskPayload(String source, String answer, List<Hit> hits, String traceId, Long costMs) {
}
