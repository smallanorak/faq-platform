package com.faqplatform.core.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.model.AnswerResult;
import com.faqplatform.core.model.AskCommand;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.FilterDecision;
import com.faqplatform.core.model.LlmCompletion;
import com.faqplatform.core.model.LlmRequest;
import com.faqplatform.core.model.LlmTurn;
import com.faqplatform.core.model.LlmUsage;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.spi.FaqPlugin;
import com.faqplatform.core.spi.FilterPlugin;
import com.faqplatform.core.spi.LlmPlugin;
import com.faqplatform.core.spi.RerankPlugin;
import com.faqplatform.core.spi.SearchPlugin;
import com.faqplatform.core.spi.SessionTurnStore;
import com.faqplatform.core.spi.SystemPromptStore;
import com.faqplatform.core.spi.TokenQuotaGuard;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Pipeline 编排规则测试：阈值裁决、过滤短路、参数校验、重排降级与候选池截断。
 */
class AnswerPipelineTest {

    private static final PipelineProperties PROPERTIES = new PipelineProperties(
            5,
            3,
            0.55,
            3000,
            500,
            "兜底话术",
            new PipelineProperties.Steps(true, false, false),
            PipelineProperties.AnswerStrategy.FAQ_FIRST,
            3,
            512);

    @Test
    void hitAboveThresholdReturnsFaqAnswer() {
        AnswerPipeline pipeline = pipelineWith(0.9, null);
        AnswerResult result = pipeline.answer(command("如何申请账号"));
        assertEquals(AnswerResult.Source.FAQ, result.source());
        assertEquals("答案1", result.answer());
        assertEquals(1, result.hits().size());
    }

    @Test
    void hitBelowThresholdFallsBack() {
        AnswerPipeline pipeline = pipelineWith(0.3, null);
        AnswerResult result = pipeline.answer(command("如何申请账号"));
        assertEquals(AnswerResult.Source.FALLBACK, result.source());
        assertEquals("兜底话术", result.answer());
    }

    @Test
    void fallbackPrefersTenantPhrase() {
        RecordingSearch search = new RecordingSearch(0.3, 1);
        AnswerPipeline pipeline = new AnswerPipeline(
                new PluginRegistry(List.of(search)), PROPERTIES, tenantId -> tenantId == 1L ? "租户 1 专属兜底" : null);
        AnswerResult result = pipeline.answer(command("如何申请账号"));
        assertEquals(AnswerResult.Source.FALLBACK, result.source());
        assertEquals("租户 1 专属兜底", result.answer());
    }

    @Test
    void fallbackFallsBackToGlobalWhenTenantHasNone() {
        RecordingSearch search = new RecordingSearch(0.3, 1);
        AnswerPipeline pipeline = new AnswerPipeline(new PluginRegistry(List.of(search)), PROPERTIES, tenantId -> null);
        assertEquals("兜底话术", pipeline.answer(command("如何申请账号")).answer());
    }

    @Test
    void fallbackSurvivesResolverFailure() {
        RecordingSearch search = new RecordingSearch(0.3, 1);
        AnswerPipeline pipeline = new AnswerPipeline(new PluginRegistry(List.of(search)), PROPERTIES, tenantId -> {
            throw new IllegalStateException("库挂了");
        });
        // 读话术失败不能让整次问答失败
        assertEquals("兜底话术", pipeline.answer(command("如何申请账号")).answer());
    }

    @Test
    void filterRejectionShortCircuits() {
        AnswerPipeline pipeline = pipelineWith(0.9, FilterDecision.block("命中敏感词"));
        AnswerResult result = pipeline.answer(command("包含敏感词的问题"));
        assertEquals(AnswerResult.Source.REJECTED, result.source());
        assertTrue(result.hits().isEmpty());
    }

    @Test
    void blankQuestionRejected() {
        AnswerPipeline pipeline = pipelineWith(0.9, null);
        assertThrows(BizException.class, () -> pipeline.answer(command("   ")));
    }

    @Test
    void rerankFailureFallsBackToRecallOrder() {
        List<FaqPlugin> plugins = new ArrayList<>();
        RecordingSearch search = new RecordingSearch(0.9, 1);
        plugins.add(search);
        plugins.add(new ThrowingRerank());
        AnswerPipeline pipeline = new AnswerPipeline(
                new PluginRegistry(plugins),
                new PipelineProperties(
                        5,
                        3,
                        0.55,
                        3000,
                        500,
                        "兜底话术",
                        new PipelineProperties.Steps(true, true, false),
                        PipelineProperties.AnswerStrategy.FAQ_FIRST,
                        3,
                        512));

        AnswerResult result = pipeline.answer(command("如何申请账号"));

        assertEquals(AnswerResult.Source.FAQ, result.source(), "重排抛异常时应沿用召回结果继续回答");
        assertEquals(1, result.hits().size());
    }

    @Test
    void rerankEnabledWidensRecallPoolThenTruncates() {
        RecordingSearch search = new RecordingSearch(0.9, 10);
        List<FaqPlugin> plugins = List.of(search, new IdentityRerank());
        AnswerPipeline pipeline = new AnswerPipeline(
                new PluginRegistry(plugins),
                new PipelineProperties(
                        3,
                        3,
                        0.55,
                        3000,
                        500,
                        "兜底话术",
                        new PipelineProperties.Steps(true, true, false),
                        PipelineProperties.AnswerStrategy.FAQ_FIRST,
                        3,
                        512));

        AnswerResult result = pipeline.answer(new AskCommand(1L, "demo-app", "如何申请账号", 3, null, "trace-1"));

        assertEquals(9, search.lastTopK, "开启重排时召回池应放大为 topK * recallFactor");
        assertEquals(3, result.hits().size(), "返回给调用方时应截断回 topK");
    }

    @Test
    void faqFirstDoesNotGenerateWithoutCandidates() {
        StubLlm llm = new StubLlm();
        AnswerPipeline pipeline = pipeline(0, 0, PipelineProperties.AnswerStrategy.FAQ_FIRST, true, llm, null);

        AnswerResult result = pipeline.answer(command("知识库里没有的问题"));

        assertEquals(AnswerResult.Source.FALLBACK, result.source(), "零候选时不生成：没有参考资料的生成等于让模型自由发挥");
        assertEquals(0, llm.calls, "FAQ_FIRST 下零候选不应调用模型");
    }

    @Test
    void faqFirstGeneratesWhenCandidatesBelowThreshold() {
        StubLlm llm = new StubLlm();
        AnswerPipeline pipeline = pipeline(0.3, 2, PipelineProperties.AnswerStrategy.FAQ_FIRST, true, llm, null);

        AnswerResult result = pipeline.answer(command("换个说法问同一件事"));

        assertEquals(AnswerResult.Source.GENERATED, result.source());
        assertEquals("模型答案", result.answer());
        assertEquals(2, llm.last.context().size(), "候选应作为参考资料传给模型");
    }

    @Test
    void tenantConfiguredModelGeneratesEvenWhenGlobalStepOff() {
        StubLlm llm = new StubLlm();
        llm.tenantConfigured = true;
        AnswerPipeline pipeline = pipeline(0.3, 2, PipelineProperties.AnswerStrategy.FAQ_FIRST, false, llm, null);

        AnswerResult result = pipeline.answer(command("换个说法问同一件事"));

        assertEquals(AnswerResult.Source.GENERATED, result.source(), "租户已配置自有模型，不应被全局生成开关挡住");
        assertEquals(1, llm.calls);
    }

    @Test
    void globalStepOffStillFallsBackWithoutTenantConfig() {
        StubLlm llm = new StubLlm();
        AnswerPipeline pipeline = pipeline(0.3, 2, PipelineProperties.AnswerStrategy.FAQ_FIRST, false, llm, null);

        assertEquals(
                AnswerResult.Source.FALLBACK,
                pipeline.answer(command("换个说法问同一件事")).source());
        assertEquals(0, llm.calls);
    }

    @Test
    void hybridGeneratesEvenWithoutCandidates() {
        StubLlm llm = new StubLlm();
        AnswerPipeline pipeline = pipeline(0, 0, PipelineProperties.AnswerStrategy.HYBRID, true, llm, null);

        assertEquals(
                AnswerResult.Source.GENERATED, pipeline.answer(command("任何问题")).source());
        assertEquals(0, llm.last.context().size());
    }

    @Test
    void llmFirstPrefersGenerationOverDirectHit() {
        StubLlm llm = new StubLlm();
        AnswerPipeline pipeline = pipeline(0.9, 1, PipelineProperties.AnswerStrategy.LLM_FIRST, true, llm, null);

        AnswerResult result = pipeline.answer(command("如何申请账号"));

        assertEquals(AnswerResult.Source.GENERATED, result.source(), "LLM_FIRST 下 FAQ 只作为参考资料");
        assertEquals(1, llm.last.context().size());
    }

    @Test
    void llmFirstFallsBackToFaqWhenModelUnavailable() {
        AnswerPipeline pipeline = pipeline(0.9, 1, PipelineProperties.AnswerStrategy.LLM_FIRST, true, null, null);

        assertEquals(AnswerResult.Source.FAQ, pipeline.answer(command("如何申请账号")).source());
    }

    @Test
    void quotaExhaustedShortCircuitsToFallback() {
        StubLlm llm = new StubLlm();
        TokenQuotaGuard guard = tenantId -> new TokenQuotaGuard.TokenQuota(100, 100);
        AnswerPipeline pipeline = generatePipeline(0.3, 2, llm, guard);

        AnswerResult result = pipeline.answer(command("换个说法问同一件事"));

        assertEquals(AnswerResult.Source.FALLBACK, result.source());
        assertTrue(result.answer().contains("今日生成额度已用完"));
        assertEquals(0, llm.calls, "额度用完不应调用模型");
    }

    @Test
    void quotaNotExhaustedGeneratesNormally() {
        StubLlm llm = new StubLlm();
        TokenQuotaGuard guard = tenantId -> new TokenQuotaGuard.TokenQuota(100, 10);
        AnswerPipeline pipeline = generatePipeline(0.3, 2, llm, guard);

        assertEquals(
                AnswerResult.Source.GENERATED,
                pipeline.answer(command("换个说法问同一件事")).source());
        assertEquals(1, llm.calls);
    }

    @Test
    void quotaGuardUnavailableOrFailureDoesNotBlockGeneration() {
        StubLlm llm = new StubLlm();
        TokenQuotaGuard failing = tenantId -> {
            throw new IllegalStateException("统计库抖动");
        };
        AnswerPipeline pipeline = generatePipeline(0.3, 2, llm, failing);

        assertEquals(
                AnswerResult.Source.GENERATED,
                pipeline.answer(command("换个说法问同一件事")).source());
    }

    @Test
    void fallbackCarriesTopCandidateAsSuggestion() {
        AnswerPipeline pipeline = pipeline(0.3, 1, PipelineProperties.AnswerStrategy.FAQ_FIRST, false, null, null);

        AnswerResult result = pipeline.answer(command("如何申请账号"));

        assertEquals(AnswerResult.Source.FALLBACK, result.source());
        assertEquals("兜底话术", result.answer(), "兜底话术本身不改写，调用方按固定文案匹配的逻辑不受影响");
        assertEquals("问题1", result.suggestion());
    }

    @Test
    void historyIsInjectedAndCurrentTurnAppended() {
        StubLlm llm = new StubLlm();
        RecordingSessionStore store = new RecordingSessionStore();
        store.history = List.of(new LlmTurn("怎么退货", "在订单页提交退货申请"));
        AnswerPipeline pipeline = pipeline(0.3, 1, PipelineProperties.AnswerStrategy.FAQ_FIRST, true, llm, store);

        pipeline.answer(new AskCommand(1L, "demo-app", "那退款呢", 3, "sess-1", "trace-1"));

        assertEquals(1, llm.last.history().size(), "上一轮问答应注入提示词");
        assertEquals("sess-1", store.appendedSession);
        assertEquals("那退款呢", store.appendedQuestion);
        assertEquals("GENERATED", store.appendedSource);
    }

    @Test
    void sessionStoreFailureDegradesToSingleTurn() {
        StubLlm llm = new StubLlm();
        SessionTurnStore broken = new SessionTurnStore() {
            @Override
            public List<LlmTurn> recentTurns(Long tenantId, String sessionId, int limit) {
                throw new IllegalStateException("库挂了");
            }

            @Override
            public void append(Long tenantId, String sessionId, String question, String answer, String source) {
                throw new IllegalStateException("库挂了");
            }
        };
        AnswerPipeline pipeline = pipeline(0.3, 1, PipelineProperties.AnswerStrategy.FAQ_FIRST, true, llm, broken);

        AnswerResult result = pipeline.answer(new AskCommand(1L, "demo-app", "如何申请账号", 3, "sess-1", "trace-1"));

        assertEquals(AnswerResult.Source.GENERATED, result.source(), "会话存储故障不能影响回答");
        assertTrue(llm.last.history().isEmpty());
    }

    @Test
    void streamAnswerEmitsIncrements() {
        StubLlm llm = new StubLlm();
        AnswerPipeline pipeline = pipeline(0.3, 1, PipelineProperties.AnswerStrategy.FAQ_FIRST, true, llm, null);
        List<String> deltas = new ArrayList<>();

        AnswerResult result = pipeline.streamAnswer(command("如何申请账号"), deltas::add);

        assertEquals(AnswerResult.Source.GENERATED, result.source());
        assertEquals(List.of("模型", "答案"), deltas);
        assertEquals("模型答案", result.answer(), "流式结果的 answer 仍应是完整文本");
    }

    @Test
    void streamAnswerWithDirectHitEmitsNothing() {
        StubLlm llm = new StubLlm();
        AnswerPipeline pipeline = pipeline(0.9, 1, PipelineProperties.AnswerStrategy.FAQ_FIRST, true, llm, null);
        List<String> deltas = new ArrayList<>();

        AnswerResult result = pipeline.streamAnswer(command("如何申请账号"), deltas::add);

        assertEquals(AnswerResult.Source.FAQ, result.source());
        assertTrue(deltas.isEmpty(), "FAQ 直出没有增量，由接入层整段补发");
    }

    @Test
    void tenantPromptIsPassedToPlugin() {
        StubLlm llm = new StubLlm();
        StubPromptStore store = new StubPromptStore();
        store.prompt = "租户口径";
        AnswerPipeline pipeline = pipeline(0.3, 1, PipelineProperties.AnswerStrategy.FAQ_FIRST, true, llm, null, store);

        AnswerResult result = pipeline.answer(new AskCommand(1L, "demo-app", "如何申请账号", 3, null, "trace-1"));

        assertEquals(AnswerResult.Source.GENERATED, result.source());
        assertEquals("租户口径", llm.last.systemPrompt());
    }

    @Test
    void blankTenantPromptFallsBackToPluginDefault() {
        StubLlm llm = new StubLlm();
        AnswerPipeline pipeline =
                pipeline(0.3, 1, PipelineProperties.AnswerStrategy.FAQ_FIRST, true, llm, null, new StubPromptStore());

        pipeline.answer(command("如何申请账号"));

        assertNull(llm.last.systemPrompt(), "未配置时应留空，由插件使用默认提示词");
    }

    @Test
    void promptStoreFailureDoesNotBlockGeneration() {
        StubLlm llm = new StubLlm();
        StubPromptStore broken = new StubPromptStore();
        broken.fail = true;
        AnswerPipeline pipeline =
                pipeline(0.3, 1, PipelineProperties.AnswerStrategy.FAQ_FIRST, true, llm, null, broken);

        AnswerResult result = pipeline.answer(command("如何申请账号"));

        assertEquals(AnswerResult.Source.GENERATED, result.source(), "提示词读取失败不能影响回答");
        assertNull(llm.last.systemPrompt());
    }

    @Test
    void generatedAnswerCarriesUsage() {
        StubLlm llm = new StubLlm();
        AnswerPipeline pipeline = pipeline(0.3, 1, PipelineProperties.AnswerStrategy.FAQ_FIRST, true, llm, null);

        AnswerResult result = pipeline.answer(command("如何申请账号"));

        assertNotNull(result.usage(), "生成结果应带回用量");
        assertEquals(11, result.usage().promptTokens());
        assertEquals(4, result.usage().completionTokens());
    }

    @Test
    void faqDirectDoesNotQueryPromptStore() {
        StubLlm llm = new StubLlm();
        StubPromptStore store = new StubPromptStore();
        store.prompt = "租户口径";
        AnswerPipeline pipeline = pipeline(0.9, 1, PipelineProperties.AnswerStrategy.FAQ_FIRST, true, llm, null, store);

        AnswerResult result = pipeline.answer(command("如何申请账号"));

        assertEquals(AnswerResult.Source.FAQ, result.source());
        assertNull(result.usage(), "FAQ 直出没有生成用量");
        assertEquals(0, store.reads, "FAQ 直出不读提示词");
        assertEquals(0, llm.calls);
    }

    /** 可配置返回值与故障行为的提示词存储。 */
    private static final class StubPromptStore implements SystemPromptStore {

        private String prompt;
        private boolean fail;
        private int reads;

        @Override
        public String promptFor(Long tenantId) {
            reads++;
            if (fail) {
                throw new IllegalStateException("库挂了");
            }
            return prompt;
        }

        @Override
        public void save(Long tenantId, String prompt) {
            if (fail) {
                throw new IllegalStateException("库挂了");
            }
            this.prompt = prompt;
        }
    }

    /** 组装一份带策略、可选模型与会话存储的编排器。 */
    private AnswerPipeline pipeline(
            double score,
            int hits,
            PipelineProperties.AnswerStrategy strategy,
            boolean generate,
            LlmPlugin llm,
            SessionTurnStore store) {
        return pipeline(score, hits, strategy, generate, llm, store, null);
    }

    /** 组装一份带租户提示词存储的编排器。 */
    private AnswerPipeline pipeline(
            double score,
            int hits,
            PipelineProperties.AnswerStrategy strategy,
            boolean generate,
            LlmPlugin llm,
            SessionTurnStore store,
            SystemPromptStore promptStore) {
        List<FaqPlugin> plugins = new ArrayList<>();
        plugins.add(new RecordingSearch(score, hits));
        if (llm != null) {
            plugins.add(llm);
        }
        PipelineProperties properties = new PipelineProperties(
                5, 3, 0.55, 3000, 500, "兜底话术", new PipelineProperties.Steps(true, false, generate), strategy, 3, 512);
        return new AnswerPipeline(new PluginRegistry(plugins), properties, null, store, promptStore);
    }

    /** 组装带生成步骤与 token 配额的编排器，供配额用例复用。 */
    private AnswerPipeline generatePipeline(double score, int hits, LlmPlugin llm, TokenQuotaGuard guard) {
        List<FaqPlugin> plugins = new ArrayList<>();
        plugins.add(new RecordingSearch(score, hits));
        plugins.add(llm);
        PipelineProperties properties = new PipelineProperties(
                5,
                3,
                0.55,
                3000,
                500,
                "兜底话术",
                new PipelineProperties.Steps(true, false, true),
                PipelineProperties.AnswerStrategy.FAQ_FIRST,
                3,
                512);
        return new AnswerPipeline(new PluginRegistry(plugins), properties, null, null, null, guard);
    }

    /** 记录最后一次请求与增量输出。 */
    private static final class StubLlm implements LlmPlugin {

        private LlmRequest last;
        private String answer = "模型答案";
        private LlmUsage usage = new LlmUsage(11, 4);
        private int calls;
        private boolean tenantConfigured;

        @Override
        public boolean tenantConfigured(Long tenantId) {
            return tenantConfigured;
        }

        @Override
        public String name() {
            return "stub-llm";
        }

        @Override
        public String generate(LlmRequest request) {
            this.last = request;
            this.calls++;
            return answer;
        }

        @Override
        public void generateStream(LlmRequest request, java.util.function.Consumer<String> onDelta) {
            this.last = request;
            this.calls++;
            onDelta.accept("模型");
            onDelta.accept("答案");
        }

        @Override
        public LlmCompletion complete(LlmRequest request, java.util.function.Consumer<String> onDelta) {
            this.last = request;
            this.calls++;
            if (onDelta != null) {
                onDelta.accept("模型");
                onDelta.accept("答案");
            }
            return new LlmCompletion(answer, usage);
        }

        @Override
        public boolean streaming() {
            return true;
        }
    }

    /** 记录写入参数，读取返回预置历史。 */
    private static final class RecordingSessionStore implements SessionTurnStore {

        private List<LlmTurn> history = List.of();
        private String appendedSession;
        private String appendedQuestion;
        private String appendedSource;

        @Override
        public List<LlmTurn> recentTurns(Long tenantId, String sessionId, int limit) {
            return history;
        }

        @Override
        public void append(Long tenantId, String sessionId, String question, String answer, String source) {
            this.appendedSession = sessionId;
            this.appendedQuestion = question;
            this.appendedSource = source;
        }
    }

    private AnswerPipeline pipelineWith(double score, FilterDecision decision) {
        SearchPlugin search = new RecordingSearch(score, 1);
        List<FaqPlugin> plugins = decision == null ? List.of(search) : List.of(search, new StubFilter(decision));
        return new AnswerPipeline(new PluginRegistry(plugins), PROPERTIES);
    }

    private AskCommand command(String question) {
        return new AskCommand(1L, "demo-app", question, 3, null, "trace-1");
    }

    /** 记录调用方要求的召回条数，并按该条数造数据。 */
    private static final class RecordingSearch implements SearchPlugin {

        private final double score;
        private final int fixedSize;
        private int lastTopK;

        private RecordingSearch(double score, int fixedSize) {
            this.score = score;
            this.fixedSize = fixedSize;
        }

        @Override
        public String name() {
            return "fake-search";
        }

        @Override
        public List<FaqHit> search(SearchRequest request) {
            this.lastTopK = request.topK();
            int size = Math.min(fixedSize, request.topK());
            List<FaqHit> hits = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                hits.add(new FaqHit(
                        (long) (i + 1), "问题" + (i + 1), "答案" + (i + 1), Math.max(0.01, score - i * 0.01), "question"));
            }
            return hits;
        }
    }

    private static final class IdentityRerank implements RerankPlugin {

        @Override
        public String name() {
            return "identity-rerank";
        }

        @Override
        public List<FaqHit> rerank(SearchRequest request, List<FaqHit> hits) {
            return hits;
        }
    }

    private static final class ThrowingRerank implements RerankPlugin {

        @Override
        public String name() {
            return "throwing-rerank";
        }

        @Override
        public List<FaqHit> rerank(SearchRequest request, List<FaqHit> hits) {
            throw new IllegalStateException("重排服务不可用");
        }
    }

    private record StubFilter(FilterDecision decision) implements FilterPlugin {
        @Override
        public String name() {
            return "stub-filter";
        }

        @Override
        public FilterDecision check(Long tenantId, String text) {
            return decision;
        }
    }
}
