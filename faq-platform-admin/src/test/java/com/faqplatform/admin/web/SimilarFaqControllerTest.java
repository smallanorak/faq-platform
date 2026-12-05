package com.faqplatform.admin.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.pipeline.PluginRegistry;
import com.faqplatform.core.spi.SearchPlugin;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 未命中 → 相似 FAQ：验证阈值放到 0、结果截断、插件故障降级三条行为。
 */
class SimilarFaqControllerTest {

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    private static SimilarFaqController controller(SearchPlugin... plugins) {
        return new SimilarFaqController(new PluginRegistry(List.of(plugins)));
    }

    private static void asTenant() {
        TenantContext.set(new TenantInfo(7L, null, "trace-1", "zh-CN"));
    }

    @Test
    @DisplayName("阈值下限取 0，且把租户与 traceId 传给插件")
    void passesZeroThresholdAndTenant() {
        asTenant();
        AtomicReference<SearchRequest> captured = new AtomicReference<>();
        SearchPlugin plugin = new FakePlugin(captured, List.of(new FaqHit(11L, "如何重置密码", "点忘记密码", 0.42, "question")));

        List<SimilarFaqController.SimilarFaq> hits =
                controller(plugin).similar("密码输错了怎么办", 5).data();

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).faqId()).isEqualTo(11L);
        assertThat(hits.get(0).score()).isEqualTo(0.42);
        assertThat(captured.get().threshold()).isZero();
        assertThat(captured.get().tenantId()).isEqualTo(7L);
        assertThat(captured.get().traceId()).isEqualTo("trace-1");
    }

    @Test
    @DisplayName("答案预览截到 80 字并带省略号，避免管理台塞满全文")
    void truncatesAnswerPreview() {
        asTenant();
        String longAnswer = "a".repeat(200);
        SearchPlugin plugin = new FakePlugin(
                new AtomicReference<>(), List.of(new FaqHit(12L, "如何申请开票", longAnswer, 0.31, "synonym")));

        SimilarFaqController.SimilarFaq hit =
                controller(plugin).similar("发票怎么开", 5).data().get(0);

        assertThat(hit.answerPreview()).hasSize(81).endsWith("…");
    }

    @Test
    @DisplayName("按 limit 截断，且分数保留三位小数")
    void respectsLimitAndRoundsScore() {
        asTenant();
        SearchPlugin plugin = new FakePlugin(
                new AtomicReference<>(),
                List.of(
                        new FaqHit(1L, "q1", "a", 0.123456, "question"),
                        new FaqHit(2L, "q2", "a", 0.2, "question"),
                        new FaqHit(3L, "q3", "a", 0.3, "question")));

        List<SimilarFaqController.SimilarFaq> hits =
                controller(plugin).similar("q", 2).data();

        assertThat(hits).hasSize(2);
        assertThat(hits.get(0).score()).isEqualTo(0.123);
    }

    @Test
    @DisplayName("首个插件抛异常时落到下一个插件，不把异常抛给管理台")
    void fallsBackWhenPluginFails() {
        asTenant();
        SearchPlugin broken = new SearchPlugin() {
            @Override
            public String name() {
                return "broken";
            }

            @Override
            public List<FaqHit> search(SearchRequest request) {
                throw new IllegalStateException("index not ready");
            }
        };
        SearchPlugin healthy =
                new FakePlugin(new AtomicReference<>(), List.of(new FaqHit(21L, "如何重置密码", "a", 0.5, "question")));

        assertThat(controller(broken, healthy).similar("密码", 5).data())
                .extracting(SimilarFaqController.SimilarFaq::faqId)
                .containsExactly(21L);
    }

    @Test
    @DisplayName("同一 FAQ 的标准问题与同义问法同时命中时只留最高分那条")
    void dedupesSameFaq() {
        asTenant();
        SearchPlugin plugin = new FakePlugin(
                new AtomicReference<>(),
                List.of(
                        new FaqHit(4L, "如何重置密码", "a", 0.31, "question"),
                        new FaqHit(4L, "如何重置密码", "a", 0.27, "synonym"),
                        new FaqHit(3L, "报销流程是什么样", "b", 0.25, "synonym")));

        List<SimilarFaqController.SimilarFaq> hits =
                controller(plugin).similar("密码输错了怎么重置", 5).data();

        assertThat(hits).extracting(SimilarFaqController.SimilarFaq::faqId).containsExactly(4L, 3L);
        assertThat(hits.get(0).score()).isEqualTo(0.31);
    }

    @Test
    @DisplayName("所有插件都无结果时返回空列表，而不是 404 或 null")
    void returnsEmptyListWhenNoCandidates() {
        asTenant();
        SearchPlugin empty = new FakePlugin(new AtomicReference<>(), List.of());

        assertThat(controller(empty).similar("完全无关的问题", 5).data()).isEmpty();
    }

    private static final class FakePlugin implements SearchPlugin {

        private final AtomicReference<SearchRequest> captured;
        private final List<FaqHit> hits;

        private FakePlugin(AtomicReference<SearchRequest> captured, List<FaqHit> hits) {
            this.captured = captured;
            this.hits = hits;
        }

        @Override
        public String name() {
            return "fake";
        }

        @Override
        public List<FaqHit> search(SearchRequest request) {
            captured.set(request);
            return hits;
        }
    }
}
