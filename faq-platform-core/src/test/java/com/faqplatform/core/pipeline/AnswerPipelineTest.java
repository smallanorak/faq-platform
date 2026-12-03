package com.faqplatform.core.pipeline;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.model.AnswerResult;
import com.faqplatform.core.model.AskCommand;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.FilterDecision;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.spi.FaqPlugin;
import com.faqplatform.core.spi.FilterPlugin;
import com.faqplatform.core.spi.SearchPlugin;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pipeline 编排规则测试：阈值裁决、过滤短路、参数校验。
 */
class AnswerPipelineTest {

    private static final PipelineProperties PROPERTIES = new PipelineProperties(
            5, 0.55, 3000, 500, "兜底话术",
            new PipelineProperties.Steps(true, false, false));

    @Test
    void hitAboveThresholdReturnsFaqAnswer() {
        AnswerPipeline pipeline = pipelineWith(0.9, null);
        AnswerResult result = pipeline.answer(command("如何申请账号"));
        assertEquals(AnswerResult.Source.FAQ, result.source());
        assertEquals("答案", result.answer());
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

    private AnswerPipeline pipelineWith(double score, FilterDecision decision) {
        SearchPlugin search = new SearchPlugin() {
            @Override
            public String name() {
                return "fake-search";
            }

            @Override
            public List<FaqHit> search(SearchRequest request) {
                return List.of(new FaqHit(1L, "如何申请账号", "答案", score, "question"));
            }
        };
        List<FaqPlugin> plugins = decision == null
                ? List.of(search)
                : List.of(search, new StubFilter(decision));
        return new AnswerPipeline(new PluginRegistry(plugins), PROPERTIES);
    }

    private AskCommand command(String question) {
        return new AskCommand(1L, "demo-app", question, 3, null, "trace-1");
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
