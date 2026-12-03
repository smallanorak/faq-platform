package com.faqplatform.core.pipeline;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.exception.PluginException;
import com.faqplatform.core.model.AnswerResult;
import com.faqplatform.core.model.AskCommand;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.FilterDecision;
import com.faqplatform.core.model.LlmRequest;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.spi.FilterPlugin;
import com.faqplatform.core.spi.LlmPlugin;
import com.faqplatform.core.spi.RerankPlugin;
import com.faqplatform.core.spi.SearchPlugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 问答编排器：过滤 -> 召回 -> 重排 -> 阈值裁决 -> 生成/兜底。
 * <p>只做编排，业务规则放在各插件与业务服务中。</p>
 */
public class AnswerPipeline {

    private static final Logger log = LoggerFactory.getLogger(AnswerPipeline.class);

    private final PluginRegistry registry;
    private final PipelineProperties properties;

    public AnswerPipeline(PluginRegistry registry, PipelineProperties properties) {
        this.registry = registry;
        this.properties = properties;
    }

    public AnswerResult answer(AskCommand command) {
        long start = System.currentTimeMillis();
        if (command.tenantId() == null) {
            throw new BizException(ErrorCode.TENANT_MISSING);
        }
        String question = normalize(command.question());
        if (question.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "问题不能为空");
        }
        if (question.length() > properties.maxQuestionLength()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "问题长度不能超过 " + properties.maxQuestionLength());
        }

        String traceId = command.traceId();
        int topK = command.topK() == null || command.topK() <= 0 ? properties.defaultTopK() : command.topK();
        // 开启重排时放大召回池，否则重排只能在 topK 内调序，失去意义
        int recallK = properties.steps().rerank()
                ? topK * Math.max(1, properties.recallFactor())
                : topK;

        // 1. 内容过滤：任一插件拒绝即短路
        if (properties.steps().filter()) {
            for (FilterPlugin filter : registry.filters()) {
                FilterDecision decision = filter.check(command.tenantId(), question);
                if (!decision.allowed()) {
                    log.info("[tenant={}][trace={}][filter={}] 命中拦截：{}",
                            command.tenantId(), traceId, filter.name(), decision.reason());
                    return new AnswerResult(AnswerResult.Source.REJECTED,
                            "您的问题包含不适宜内容，请调整后重试。", List.of(), traceId,
                            System.currentTimeMillis() - start);
                }
                if (decision.text() != null && !decision.text().isBlank()) {
                    question = decision.text();
                }
            }
        }

        SearchRequest request = new SearchRequest(command.tenantId(), question, recallK,
                properties.defaultThreshold(), null, traceId);

        // 2. 召回 + 3. 重排
        List<FaqHit> hits = search(request);
        if (properties.steps().rerank() && !hits.isEmpty()) {
            hits = rerank(request, hits);
        }
        hits = limit(hits, topK);

        // 4. 阈值裁决：命中即 FAQ 直出，不调用大模型
        FaqHit top = hits.isEmpty() ? null : hits.get(0);
        AnswerResult result;
        if (top != null && top.score() >= request.threshold()) {
            result = new AnswerResult(AnswerResult.Source.FAQ, top.answer(), hits, traceId, 0);
        } else if (properties.steps().generate() && !hits.isEmpty()) {
            result = generate(request, hits, traceId);
        } else {
            result = new AnswerResult(AnswerResult.Source.FALLBACK, properties.fallbackAnswer(), hits, traceId, 0);
        }

        long cost = System.currentTimeMillis() - start;
        if (cost > properties.timeoutMs()) {
            log.warn("[tenant={}][trace={}] 问答耗时 {}ms 超过预期上限 {}ms",
                    command.tenantId(), traceId, cost, properties.timeoutMs());
        }
        return result.withCostMs(cost);
    }

    private List<FaqHit> search(SearchRequest request) {
        SearchPlugin plugin = registry.pickSearch(request).orElse(null);
        if (plugin == null) {
            log.warn("[tenant={}][trace={}] 没有可用的召回插件，返回空结果",
                    request.tenantId(), request.traceId());
            return List.of();
        }
        try {
            List<FaqHit> hits = plugin.search(request);
            return normalizeHits(hits, request.topK());
        } catch (RuntimeException ex) {
            log.error("[tenant={}][trace={}][plugin={}] 召回失败，降级为空结果",
                    request.tenantId(), request.traceId(), plugin.name(), ex);
            return List.of();
        }
    }

    private List<FaqHit> rerank(SearchRequest request, List<FaqHit> hits) {
        RerankPlugin plugin = registry.rerank().orElse(null);
        if (plugin == null) {
            return hits;
        }
        try {
            List<FaqHit> reranked = plugin.rerank(request, hits);
            return reranked == null || reranked.isEmpty() ? hits : normalizeHits(reranked, request.topK());
        } catch (PluginException ex) {
            log.warn("[tenant={}][trace={}] 重排插件 {} 执行失败，沿用召回顺序",
                    request.tenantId(), request.traceId(), ex.pluginName());
            return hits;
        } catch (RuntimeException ex) {
            // 重排属增强步骤，任何异常都不应让整次问答失败
            log.error("[tenant={}][trace={}][plugin={}] 重排异常，沿用召回顺序",
                    request.tenantId(), request.traceId(), plugin.name(), ex);
            return hits;
        }
    }

    private AnswerResult generate(SearchRequest request, List<FaqHit> hits, String traceId) {
        LlmPlugin plugin = registry.llm().orElse(null);
        if (plugin == null) {
            return new AnswerResult(AnswerResult.Source.FALLBACK, properties.fallbackAnswer(), hits, traceId, 0);
        }
        try {
            String answer = plugin.generate(new LlmRequest(null, request.question(), hits));
            if (answer == null || answer.isBlank()) {
                return new AnswerResult(AnswerResult.Source.FALLBACK, properties.fallbackAnswer(), hits, traceId, 0);
            }
            return new AnswerResult(AnswerResult.Source.GENERATED, answer, hits, traceId, 0);
        } catch (RuntimeException ex) {
            log.error("[tenant={}][trace={}][plugin={}] 生成失败，降级为兜底答案",
                    request.tenantId(), traceId, plugin.name(), ex);
            return new AnswerResult(AnswerResult.Source.FALLBACK, properties.fallbackAnswer(), hits, traceId, 0);
        }
    }

    /** 去重（同 faqId 取最高分）、按分数倒序、截断 topK。 */
    private List<FaqHit> normalizeHits(List<FaqHit> hits, int topK) {
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        Map<Long, FaqHit> merged = new LinkedHashMap<>();
        for (FaqHit hit : hits) {
            merged.merge(hit.faqId(), hit, (left, right) -> left.score() >= right.score() ? left : right);
        }
        List<FaqHit> sorted = new ArrayList<>(merged.values());
        sorted.sort(Comparator.comparingDouble(FaqHit::score).reversed());
        return sorted.size() > topK ? List.copyOf(sorted.subList(0, topK)) : List.copyOf(sorted);
    }

    /** 截断到调用方要求的条数。 */
    private List<FaqHit> limit(List<FaqHit> hits, int topK) {
        if (hits.size() <= topK) {
            return hits;
        }
        return List.copyOf(hits.subList(0, topK));
    }

    /** 归一化：去首尾空白、压缩连续空白、英文转小写；全角标点转半角。 */
    private String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder(raw.length());
        for (char c : raw.toCharArray()) {
            if (c >= '！' && c <= '～') {
                builder.append((char) (c - 0xFEE0));
            } else if (c == '　') {
                builder.append(' ');
            } else {
                builder.append(c);
            }
        }
        return builder.toString().trim().replaceAll("\\s+", " ").toLowerCase();
    }
}
