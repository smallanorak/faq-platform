package com.faqplatform.core.pipeline;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.exception.PluginException;
import com.faqplatform.core.model.AnswerResult;
import com.faqplatform.core.model.AskCommand;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.FilterDecision;
import com.faqplatform.core.model.LlmCompletion;
import com.faqplatform.core.model.LlmRequest;
import com.faqplatform.core.model.LlmTurn;
import com.faqplatform.core.model.LlmUsage;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.spi.ChitchatPlugin;
import com.faqplatform.core.spi.FallbackPhraseResolver;
import com.faqplatform.core.spi.FilterPlugin;
import com.faqplatform.core.spi.LlmPlugin;
import com.faqplatform.core.spi.QueryRewritePlugin;
import com.faqplatform.core.spi.RerankPlugin;
import com.faqplatform.core.spi.SearchPlugin;
import com.faqplatform.core.spi.SessionTurnStore;
import com.faqplatform.core.spi.SystemPromptStore;
import com.faqplatform.core.spi.TokenQuotaGuard;
import com.faqplatform.core.tenant.GenerationGate;
import com.faqplatform.core.text.TextNormalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 问答编排器：过滤 -> 召回 -> 重排 -> 阈值裁决 -> 生成/兜底。
 * <p>只做编排，业务规则放在各插件与业务服务中。</p>
 */
public class AnswerPipeline {

    private static final Logger log = LoggerFactory.getLogger(AnswerPipeline.class);

    private final PluginRegistry registry;
    private final PipelineProperties properties;
    /** 可选：租户自定义兜底话术。为 null 时一律用全局配置，保持 Lite 模式零依赖。 */
    private final FallbackPhraseResolver fallbackPhraseResolver;
    /** 可选：会话轮次存储，用于多轮上下文。为 null 时按单轮处理。 */
    private final SessionTurnStore sessionTurnStore;
    /** 可选：租户级系统提示词。为 null 时使用插件默认提示词。 */
    private final SystemPromptStore systemPromptStore;
    /** 可选：租户 token 配额。为 null 时不限制生成。 */
    private final TokenQuotaGuard tokenQuotaGuard;
    /** 可选：接入模式闸门。为 null（或返回值异常）时按放行处理。 */
    private final GenerationGate generationGate;

    public AnswerPipeline(PluginRegistry registry, PipelineProperties properties) {
        this(registry, properties, null, null, null, null);
    }

    public AnswerPipeline(
            PluginRegistry registry, PipelineProperties properties, FallbackPhraseResolver fallbackPhraseResolver) {
        this(registry, properties, fallbackPhraseResolver, null, null, null);
    }

    public AnswerPipeline(
            PluginRegistry registry,
            PipelineProperties properties,
            FallbackPhraseResolver fallbackPhraseResolver,
            SessionTurnStore sessionTurnStore) {
        this(registry, properties, fallbackPhraseResolver, sessionTurnStore, null, null);
    }

    public AnswerPipeline(
            PluginRegistry registry,
            PipelineProperties properties,
            FallbackPhraseResolver fallbackPhraseResolver,
            SessionTurnStore sessionTurnStore,
            SystemPromptStore systemPromptStore) {
        this(registry, properties, fallbackPhraseResolver, sessionTurnStore, systemPromptStore, null);
    }

    public AnswerPipeline(
            PluginRegistry registry,
            PipelineProperties properties,
            FallbackPhraseResolver fallbackPhraseResolver,
            SessionTurnStore sessionTurnStore,
            SystemPromptStore systemPromptStore,
            TokenQuotaGuard tokenQuotaGuard) {
        this(registry, properties, fallbackPhraseResolver, sessionTurnStore, systemPromptStore, tokenQuotaGuard, null);
    }

    public AnswerPipeline(
            PluginRegistry registry,
            PipelineProperties properties,
            FallbackPhraseResolver fallbackPhraseResolver,
            SessionTurnStore sessionTurnStore,
            SystemPromptStore systemPromptStore,
            TokenQuotaGuard tokenQuotaGuard,
            GenerationGate generationGate) {
        this.registry = registry;
        this.properties = properties;
        this.fallbackPhraseResolver = fallbackPhraseResolver;
        this.sessionTurnStore = sessionTurnStore;
        this.systemPromptStore = systemPromptStore;
        this.tokenQuotaGuard = tokenQuotaGuard;
        this.generationGate = generationGate;
    }

    /**
     * 取兜底文案：优先租户配置，取不到或出错都回落全局配置。
     * <p>话术是锦上添花，任何异常都不能让一次问答失败。</p>
     */
    private String fallbackText(Long tenantId) {
        if (fallbackPhraseResolver != null && tenantId != null) {
            try {
                String custom = fallbackPhraseResolver.resolveFallback(tenantId);
                if (custom != null && !custom.isBlank()) {
                    return custom;
                }
            } catch (RuntimeException ex) {
                log.warn("[tenant={}] 读取租户兜底话术失败，回落全局配置", tenantId, ex);
            }
        }
        return properties.fallbackAnswer();
    }

    public AnswerResult answer(AskCommand command) {
        return run(command, null);
    }

    /**
     * 流式问答：生成阶段每产出一段增量调用 {@code onDelta}。
     *
     * <p>直接命中 FAQ 或走兜底时不会调用 {@code onDelta}，由接入层把 {@code answer()}
     * 里的整段文本一次发出；调用方据「是否收到过增量」判断走哪种收尾方式。</p>
     */
    public AnswerResult streamAnswer(AskCommand command, Consumer<String> onDelta) {
        return run(command, onDelta);
    }

    private AnswerResult run(AskCommand command, Consumer<String> onDelta) {
        long start = System.currentTimeMillis();
        if (command.tenantId() == null) {
            throw new BizException(ErrorCode.TENANT_MISSING);
        }
        String question = TextNormalizer.normalize(command.question());
        if (question.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "问题不能为空");
        }
        if (question.length() > properties.maxQuestionLength()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "问题长度不能超过 " + properties.maxQuestionLength());
        }

        String traceId = command.traceId();
        int topK = command.topK() == null || command.topK() <= 0 ? properties.defaultTopK() : command.topK();
        // 开启重排时放大召回池，否则重排只能在 topK 内调序，失去意义
        int recallK = properties.steps().rerank() ? topK * Math.max(1, properties.recallFactor()) : topK;

        List<LlmTurn> history = loadHistory(command);
        question = rewriteQuestion(command, question, history);

        // 1. 内容过滤：任一插件拒绝即短路
        if (properties.steps().filter()) {
            for (FilterPlugin filter : registry.filters()) {
                FilterDecision decision = filter.check(command.tenantId(), question);
                if (!decision.allowed()) {
                    log.info(
                            "[tenant={}][trace={}][filter={}] 命中拦截：{}",
                            command.tenantId(),
                            traceId,
                            filter.name(),
                            decision.reason());
                    return new AnswerResult(
                            AnswerResult.Source.REJECTED,
                            "您的问题包含不适宜内容，请调整后重试。",
                            List.of(),
                            traceId,
                            System.currentTimeMillis() - start);
                }
                if (decision.text() != null && !decision.text().isBlank()) {
                    question = decision.text();
                }
            }
        }

        SearchRequest request =
                new SearchRequest(command.tenantId(), question, recallK, properties.defaultThreshold(), null, traceId);

        // 2. 召回 + 3. 重排
        List<FaqHit> hits = search(request);
        if (properties.steps().rerank() && !hits.isEmpty()) {
            hits = rerank(request, hits);
        }
        hits = limit(hits, topK);

        // 4. 裁决：按策略决定直出 FAQ、交给模型还是兜底
        AnswerResult result = decide(request, command, hits, history, traceId, onDelta);

        long cost = System.currentTimeMillis() - start;
        if (cost > properties.timeoutMs()) {
            log.warn(
                    "[tenant={}][trace={}] 问答耗时 {}ms 超过预期上限 {}ms",
                    command.tenantId(),
                    traceId,
                    cost,
                    properties.timeoutMs());
        }
        result = result.withCostMs(cost);
        appendTurn(command, question, result);
        return result;
    }

    /**
     * 接入模式闸门是否放行生成。闸门读库异常一律放行：
     * 它决定的是「能不能生成」，不是安全边界，故障时不应把问答整体降级成兜底。
     */
    private boolean generationAllowed(Long tenantId) {
        if (generationGate == null || tenantId == null) {
            return true;
        }
        try {
            return generationGate.allowGeneration(tenantId);
        } catch (RuntimeException ex) {
            log.warn("[tenant={}] 读取接入模式失败，按允许生成处理", tenantId, ex);
            return true;
        }
    }

    /**
     * 按 {@link PipelineProperties.AnswerStrategy} 在 FAQ 直出、模型生成与兜底之间取舍。
     *
     * <p>FAQ_FIRST 下零候选不生成：没有参考资料的生成等于让模型自由发挥，与「答案可追溯到
     * 人工审核内容」的定位冲突。HYBRID / LLM_FIRST 才允许零候选生成。</p>
     */
    private AnswerResult decide(
            SearchRequest request,
            AskCommand command,
            List<FaqHit> hits,
            List<LlmTurn> history,
            String traceId,
            Consumer<String> onDelta) {
        FaqHit top = hits.isEmpty() ? null : hits.get(0);
        boolean direct = top != null && top.score() >= request.threshold();
        boolean generationAllowed = generationAllowed(command.tenantId());
        LlmPlugin llm = registry.llmFor(command.tenantId()).orElse(null);
        // 平台默认生成开关是运维默认；租户显式配置自有模型时按该租户放行，否则「配了不能用」。
        boolean llmReady = generationAllowed
                && llm != null
                && (properties.steps().generate() || llm.tenantConfigured(command.tenantId()));
        PipelineProperties.AnswerStrategy strategy = properties.answerStrategy();

        if (direct && strategy != PipelineProperties.AnswerStrategy.LLM_FIRST) {
            return new AnswerResult(AnswerResult.Source.FAQ, top.answer(), hits, traceId, 0);
        }
        if (llmReady && (strategy != PipelineProperties.AnswerStrategy.FAQ_FIRST || !hits.isEmpty())) {
            return generate(request, hits, history, traceId, onDelta);
        }
        if (direct) {
            return new AnswerResult(AnswerResult.Source.FAQ, top.answer(), hits, traceId, 0);
        }
        AnswerResult chitchat =
                generationAllowed ? chitchat(request.question(), command.tenantId(), hits, traceId) : null;
        if (chitchat != null) {
            return chitchat;
        }
        return fallback(command.tenantId(), hits, traceId);
    }

    /**
     * 兜底结果。有候选时带上最高分那条的标准问题作为 {@code suggestion}，
     * 前端可渲染「你是不是想问…」；不改写 answer 本身，避免调用方按固定话术做匹配时失效。
     */
    private AnswerResult fallback(Long tenantId, List<FaqHit> hits, String traceId) {
        String suggestion = hits.isEmpty() ? null : hits.get(0).question();
        return new AnswerResult(AnswerResult.Source.FALLBACK, fallbackText(tenantId), hits, traceId, 0, suggestion);
    }

    /** 多轮改写：有历史且装配改写插件时，把含指代的当前问题改写为完整查询；失败沿用原问题。 */
    private String rewriteQuestion(AskCommand command, String question, List<LlmTurn> history) {
        if (history.isEmpty()) {
            return question;
        }
        QueryRewritePlugin plugin = registry.rewrite().orElse(null);
        if (plugin == null) {
            return question;
        }
        try {
            String rewritten = plugin.rewrite(command.tenantId(), question, history);
            if (rewritten != null && !rewritten.isBlank()) {
                return TextNormalizer.normalize(rewritten);
            }
        } catch (RuntimeException ex) {
            log.warn(
                    "[tenant={}][trace={}][plugin={}] 多轮改写失败，沿用原问题",
                    command.tenantId(),
                    command.traceId(),
                    plugin.name(),
                    ex);
        }
        return question;
    }

    /** 未命中 FAQ 且不生成时，先尝试闲聊，命中则返回闲聊回复；否则返回 null 让调用方继续兜底。 */
    private AnswerResult chitchat(String question, Long tenantId, List<FaqHit> hits, String traceId) {
        ChitchatPlugin plugin = registry.chitchat().orElse(null);
        if (plugin == null) {
            return null;
        }
        try {
            return plugin.match(tenantId, question)
                    .filter(answer -> !answer.isBlank())
                    .map(answer -> new AnswerResult(AnswerResult.Source.CHITCHAT, answer, hits, traceId, 0))
                    .orElse(null);
        } catch (RuntimeException ex) {
            log.warn("[tenant={}][trace={}][plugin={}] 闲聊匹配失败，回落兜底", tenantId, traceId, plugin.name(), ex);
            return null;
        }
    }

    /** 取会话最近若干轮。存储异常时按单轮处理，不影响回答。 */
    private List<LlmTurn> loadHistory(AskCommand command) {
        int turns = properties.sessionHistoryTurns();
        if (sessionTurnStore == null
                || turns <= 0
                || command.sessionId() == null
                || command.sessionId().isBlank()) {
            return List.of();
        }
        try {
            List<LlmTurn> history = sessionTurnStore.recentTurns(command.tenantId(), command.sessionId(), turns);
            return history == null ? List.of() : history;
        } catch (RuntimeException ex) {
            log.warn("[tenant={}][trace={}] 读取会话历史失败，按单轮处理", command.tenantId(), command.traceId(), ex);
            return List.of();
        }
    }

    /** 记录本轮问答。写失败只记日志：历史是增强项，不能反过来让一次成功的回答变成失败。 */
    private void appendTurn(AskCommand command, String question, AnswerResult result) {
        if (sessionTurnStore == null
                || command.sessionId() == null
                || command.sessionId().isBlank()
                || result.source() == AnswerResult.Source.REJECTED) {
            return;
        }
        try {
            sessionTurnStore.append(
                    command.tenantId(),
                    command.sessionId(),
                    question,
                    result.answer(),
                    result.source().name());
        } catch (RuntimeException ex) {
            log.warn("[tenant={}][trace={}] 写入会话历史失败", command.tenantId(), command.traceId(), ex);
        }
    }

    /**
     * 依次尝试所有可用召回插件，前一个返回空或抛异常时落到下一个。
     *
     * <p>不「择一」的原因：装了 ES 之后内存插件仍在，ES 抖动时如果直接返回空，
     * 调用方看到的是「没有答案」而不是「降级答案」；逐个退让能把故障对问答质量的影响
     * 限制在「这一条没命中」而不是「整站不可用」。代价是未命中时多一次内存查询，
     * 与一次网络故障相比可以忽略。</p>
     */
    private List<FaqHit> search(SearchRequest request) {
        List<SearchPlugin> candidates = registry.searchCandidates(request);
        if (candidates.isEmpty()) {
            log.warn("[tenant={}][trace={}] 没有可用的召回插件，返回空结果", request.tenantId(), request.traceId());
            return List.of();
        }
        for (SearchPlugin plugin : candidates) {
            try {
                List<FaqHit> hits = plugin.search(request);
                if (hits != null && !hits.isEmpty()) {
                    return normalizeHits(hits, request.topK());
                }
                log.debug(
                        "[tenant={}][trace={}][plugin={}] 召回为空，尝试下一个插件",
                        request.tenantId(),
                        request.traceId(),
                        plugin.name());
            } catch (RuntimeException ex) {
                log.error(
                        "[tenant={}][trace={}][plugin={}] 召回失败，尝试下一个插件",
                        request.tenantId(),
                        request.traceId(),
                        plugin.name(),
                        ex);
            }
        }
        return List.of();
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
            log.warn(
                    "[tenant={}][trace={}] 重排插件 {} 执行失败，沿用召回顺序",
                    request.tenantId(),
                    request.traceId(),
                    ex.pluginName());
            return hits;
        } catch (RuntimeException ex) {
            // 重排属增强步骤，任何异常都不应让整次问答失败
            log.error(
                    "[tenant={}][trace={}][plugin={}] 重排异常，沿用召回顺序",
                    request.tenantId(),
                    request.traceId(),
                    plugin.name(),
                    ex);
            return hits;
        }
    }

    private AnswerResult generate(
            SearchRequest request, List<FaqHit> hits, List<LlmTurn> history, String traceId, Consumer<String> onDelta) {
        LlmPlugin plugin = registry.llmFor(request.tenantId()).orElse(null);
        if (plugin == null) {
            return fallback(request.tenantId(), hits, traceId);
        }
        AnswerResult quotaBlocked = checkQuota(request.tenantId(), hits, traceId);
        if (quotaBlocked != null) {
            return quotaBlocked;
        }
        LlmRequest llmRequest = new LlmRequest(
                systemPrompt(request.tenantId()),
                request.tenantId(),
                request.question(),
                hits,
                history,
                properties.generateMaxTokens());
        String text;
        LlmUsage usage;
        long startedAt = System.currentTimeMillis();
        try {
            LlmCompletion completion = plugin.complete(llmRequest, onDelta);
            text = completion == null || completion.text() == null ? "" : completion.text();
            usage = completion == null ? null : completion.usage();
        } catch (RuntimeException ex) {
            log.error(
                    "[tenant={}][trace={}][plugin={}] 生成失败，降级为兜底答案 costMs={} err={}",
                    request.tenantId(),
                    traceId,
                    plugin.name(),
                    System.currentTimeMillis() - startedAt,
                    ex.getClass().getSimpleName(),
                    ex);
            return fallback(request.tenantId(), hits, traceId);
        }
        if (text.isEmpty()) {
            return fallback(request.tenantId(), hits, traceId);
        }
        return new AnswerResult(AnswerResult.Source.GENERATED, text, hits, traceId, 0, null, usage);
    }

    /**
     * 生成前的配额检查。返回 null 表示放行；非 null 表示额度已用完，直接用该兜底结果短路。
     *
     * <p>配额只拦生成、不拦问答：额度用完后本次按兜底返回，调用方仍拿到「有答案」的结果，
     * 只是不带模型改写。查询异常同样放行，避免护栏把一次可用的问答变成 500。</p>
     */
    private AnswerResult checkQuota(Long tenantId, List<FaqHit> hits, String traceId) {
        if (tokenQuotaGuard == null) {
            return null;
        }
        TokenQuotaGuard.TokenQuota quota;
        try {
            quota = tokenQuotaGuard.quotaOf(tenantId);
        } catch (RuntimeException ex) {
            log.warn("[tenant={}][trace={}] 查询 token 配额异常，本次不限制生成", tenantId, traceId, ex);
            return null;
        }
        if (quota == null || !quota.exhausted()) {
            return null;
        }
        log.warn(
                "[tenant={}][trace={}] 当日生成额度已用完：limit={} used={}",
                tenantId,
                traceId,
                quota.dailyLimit(),
                quota.usedToday());
        String suggestion = hits.isEmpty() ? null : hits.get(0).question();
        return new AnswerResult(
                AnswerResult.Source.FALLBACK, quotaExhaustedText(tenantId), hits, traceId, 0, suggestion);
    }

    /** 额度用完的兜底文案：保留租户兜底话术，并在末尾标注原因，便于调用方与客服感知。 */
    private String quotaExhaustedText(Long tenantId) {
        return fallbackText(tenantId) + "（今日生成额度已用完，本次按标准问答返回）";
    }

    /**
     * 取租户提示词：查库失败或未配置都返回 null，由插件回落默认值。
     * <p>提示词只影响生成口径，任何异常都不应让问答失败。</p>
     */
    private String systemPrompt(Long tenantId) {
        if (systemPromptStore == null || tenantId == null) {
            return null;
        }
        try {
            String prompt = systemPromptStore.promptFor(tenantId);
            return prompt == null || prompt.isBlank() ? null : prompt;
        } catch (RuntimeException ex) {
            log.warn("[tenant={}] 读取租户系统提示词失败，使用默认提示词", tenantId, ex);
            return null;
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
}
