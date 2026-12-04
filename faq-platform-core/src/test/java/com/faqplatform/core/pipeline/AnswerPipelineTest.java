package com.faqplatform.core.pipeline;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.model.AnswerResult;
import com.faqplatform.core.model.AskCommand;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.FilterDecision;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.spi.FaqPlugin;
import com.faqplatform.core.spi.FilterPlugin;
import com.faqplatform.core.spi.RerankPlugin;
import com.faqplatform.core.spi.SearchPlugin;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pipeline 编排规则测试：阈值裁决、过滤短路、参数校验、重排降级与候选池截断。
 */
class AnswerPipelineTest {

    private static final PipelineProperties PROPERTIES = new PipelineProperties(
            5, 3, 0.55, 3000, 500, "兜底话术",
            new PipelineProperties.Steps(true, false, false));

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
        AnswerPipeline pipeline = new AnswerPipeline(new PluginRegistry(List.of(search)), PROPERTIES,
                tenantId -> tenantId == 1L ? "租户 1 专属兜底" : null);
        AnswerResult result = pipeline.answer(command("如何申请账号"));
        assertEquals(AnswerResult.Source.FALLBACK, result.source());
        assertEquals("租户 1 专属兜底", result.answer());
    }

    @Test
    void fallbackFallsBackToGlobalWhenTenantHasNone() {
        RecordingSearch search = new RecordingSearch(0.3, 1);
        AnswerPipeline pipeline = new AnswerPipeline(new PluginRegistry(List.of(search)), PROPERTIES,
                tenantId -> null);
        assertEquals("兜底话术", pipeline.answer(command("如何申请账号")).answer());
    }

    @Test
    void fallbackSurvivesResolverFailure() {
        RecordingSearch search = new RecordingSearch(0.3, 1);
        AnswerPipeline pipeline = new AnswerPipeline(new PluginRegistry(List.of(search)), PROPERTIES,
                tenantId -> {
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
        AnswerPipeline pipeline = new AnswerPipeline(new PluginRegistry(plugins),
                new PipelineProperties(5, 3, 0.55, 3000, 500, "兜底话术",
                        new PipelineProperties.Steps(true, true, false)));

        AnswerResult result = pipeline.answer(command("如何申请账号"));

        assertEquals(AnswerResult.Source.FAQ, result.source(), "重排抛异常时应沿用召回结果继续回答");
        assertEquals(1, result.hits().size());
    }

    @Test
    void rerankEnabledWidensRecallPoolThenTruncates() {
        RecordingSearch search = new RecordingSearch(0.9, 10);
        List<FaqPlugin> plugins = List.of(search, new IdentityRerank());
        AnswerPipeline pipeline = new AnswerPipeline(new PluginRegistry(plugins),
                new PipelineProperties(3, 3, 0.55, 3000, 500, "兜底话术",
                        new PipelineProperties.Steps(true, true, false)));

        AnswerResult result = pipeline.answer(new AskCommand(1L, "demo-app", "如何申请账号", 3, null, "trace-1"));

        assertEquals(9, search.lastTopK, "开启重排时召回池应放大为 topK * recallFactor");
        assertEquals(3, result.hits().size(), "返回给调用方时应截断回 topK");
    }

    private AnswerPipeline pipelineWith(double score, FilterDecision decision) {
        SearchPlugin search = new RecordingSearch(score, 1);
        List<FaqPlugin> plugins = decision == null
                ? List.of(search)
                : List.of(search, new StubFilter(decision));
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
                hits.add(new FaqHit((long) (i + 1), "问题" + (i + 1), "答案" + (i + 1),
                        Math.max(0.01, score - i * 0.01), "question"));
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
