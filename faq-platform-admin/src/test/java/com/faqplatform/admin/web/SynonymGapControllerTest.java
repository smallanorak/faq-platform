package com.faqplatform.admin.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.pipeline.PluginRegistry;
import com.faqplatform.core.spi.SearchPlugin;
import com.faqplatform.faq.service.FaqService;
import com.faqplatform.statistic.FeedbackTodoQuery;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 同义问法补全：候选归属、候选下限、条数上限与排序。
 */
class SynonymGapControllerTest {

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    private static void asTenant() {
        TenantContext.set(new TenantInfo(7L, null, "trace-1", "zh-CN"));
    }

    /** 用真实未命中问句 → 该问句命中的 faqId 与分数造一个召回结果。 */
    private static SearchPlugin plugin(Map<String, FaqHit> byQuestion) {
        return new SearchPlugin() {
            @Override
            public String name() {
                return "fake";
            }

            @Override
            public List<FaqHit> search(SearchRequest request) {
                FaqHit hit = byQuestion.get(request.question());
                return hit == null ? List.of() : List.of(hit);
            }
        };
    }

    private static FeedbackTodoQuery todo(Map<String, Long> counts) {
        FeedbackTodoQuery query = mock(FeedbackTodoQuery.class);
        List<FeedbackTodoQuery.MissedItem> items = new ArrayList<>();
        counts.forEach((question, count) ->
                items.add(new FeedbackTodoQuery.MissedItem(question, count, null, List.of(question))));
        when(query.recentMissed(7L, 30, 150)).thenReturn(items);
        return query;
    }

    private static FaqService faqService(List<FaqService.SynonymGap> gaps) {
        FaqService service = mock(FaqService.class);
        when(service.synonymGaps(7L, 3, 200)).thenReturn(gaps);
        when(service.synonymGapsByIds(eq(7L), anyCollection(), eq(3))).thenAnswer(invocation -> {
            Collection<Long> ids = invocation.getArgument(1);
            Map<Long, FaqService.SynonymGap> byId = new HashMap<>();
            for (FaqService.SynonymGap gap : gaps) {
                if (ids.contains(gap.faqId())) {
                    byId.put(gap.faqId(), gap);
                }
            }
            return byId;
        });
        when(service.synonymsOfMany(eq(7L), anyCollection())).thenReturn(Map.of());
        return service;
    }

    /** 多命中版本：同一问句召回若干条，用来验证候选不只认 top1。 */
    private static SearchPlugin multiPlugin(Map<String, List<FaqHit>> byQuestion) {
        return new SearchPlugin() {
            @Override
            public String name() {
                return "fake";
            }

            @Override
            public List<FaqHit> search(SearchRequest request) {
                return byQuestion.getOrDefault(request.question(), List.of());
            }
        };
    }

    @Test
    @DisplayName("候选按归属挂到缺口条目上，低于 0.3 的说法不进候选")
    void attachesSuggestionsOnlyAboveFloor() {
        asTenant();
        Map<String, FaqHit> hits = new HashMap<>();
        hits.put("入职要带啥", new FaqHit(101L, "入职需要哪些材料", "a", 0.62, "question"));
        hits.put("公司附近有没有健身房", new FaqHit(101L, "入职需要哪些材料", "a", 0.25, "question"));
        SynonymGapController controller = new SynonymGapController(
                faqService(List.of(new FaqService.SynonymGap(101L, "入职需要哪些材料", 0))),
                new PluginRegistry(List.of(plugin(hits))),
                todo(Map.of("入职要带啥", 9L, "公司附近有没有健身房", 4L)));

        List<SynonymGapController.GapView> gaps = controller.gaps(3, 20, 30).data();

        assertThat(gaps).hasSize(1);
        assertThat(gaps.get(0).suggestions())
                .extracting(SynonymGapController.Suggestion::question)
                .containsExactly("入职要带啥");
        assertThat(gaps.get(0).suggestions().get(0).asks()).isEqualTo(9L);
    }

    @Test
    @DisplayName("命中已补满同义问法的 FAQ 时不出现在建议里")
    void ignoresHitsOutsideGapSet() {
        asTenant();
        Map<String, FaqHit> hits = Map.of("工资条在哪看", new FaqHit(999L, "怎么查工资条", "a", 0.71, "question"));
        SynonymGapController controller = new SynonymGapController(
                faqService(List.of(new FaqService.SynonymGap(101L, "入职需要哪些材料", 0))),
                new PluginRegistry(List.of(plugin(hits))),
                todo(Map.of("工资条在哪看", 12L)));

        assertThat(controller.gaps(3, 20, 30).data().get(0).suggestions()).isEmpty();
    }

    @Test
    @DisplayName("每条 FAQ 最多 3 个候选，按相似度倒序；有候选的排在前面")
    void capsSuggestionsAndSortsGaps() {
        asTenant();
        Map<String, FaqHit> hits = new HashMap<>();
        String[] questions = {"入职带啥", "入职材料", "报到带什么", "入职要准备什么", "入职需要什么"};
        double[] scores = {0.4, 0.8, 0.6, 0.5, 0.45};
        Map<String, Long> counts = new HashMap<>();
        for (int i = 0; i < questions.length; i++) {
            hits.put(questions[i], new FaqHit(101L, "入职需要哪些材料", "a", scores[i], "question"));
            counts.put(questions[i], 1L);
        }
        SynonymGapController controller = new SynonymGapController(
                faqService(List.of(
                        new FaqService.SynonymGap(102L, "年假可以跨年使用吗", 2),
                        new FaqService.SynonymGap(101L, "入职需要哪些材料", 0))),
                new PluginRegistry(List.of(plugin(hits))),
                todo(counts));

        List<SynonymGapController.GapView> gaps = controller.gaps(3, 20, 30).data();

        assertThat(gaps).extracting(SynonymGapController.GapView::faqId).containsExactly(101L, 102L);
        assertThat(gaps.get(0).suggestions()).hasSize(3);
        assertThat(gaps.get(0).suggestions())
                .extracting(SynonymGapController.Suggestion::score)
                .containsExactly(0.8, 0.6, 0.5);
    }

    @Test
    @DisplayName("没有未命中问题时不召回、不查缺口")
    void skipsScanWhenNothingMissed() {
        asTenant();
        FeedbackTodoQuery query = mock(FeedbackTodoQuery.class);
        when(query.recentMissed(7L, 30, 150)).thenReturn(List.of());
        FaqService service = mock(FaqService.class);
        when(service.synonymGapsByIds(eq(7L), anyCollection(), eq(3))).thenReturn(Map.of());
        when(service.synonymGaps(7L, 3, 200)).thenReturn(List.of());
        SynonymGapController controller = new SynonymGapController(service, new PluginRegistry(List.of()), query);

        assertThat(controller.gaps(3, 20, 30).data()).isEmpty();
        org.mockito.Mockito.verify(service, org.mockito.Mockito.never())
                .synonymGapsByIds(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    @DisplayName("候选不只认 top1：最像的那条已补满时，仍挂到次优的缺口条目上")
    void attachesToGapBelowTop1() {
        asTenant();
        Map<String, List<FaqHit>> hits = Map.of(
                "年假可以跨年吗",
                List.of(
                        new FaqHit(999L, "请假怎么提交", "a", 0.57, "question"),
                        new FaqHit(102L, "年假可以跨年使用吗", "a", 0.41, "question")));
        SynonymGapController controller = new SynonymGapController(
                faqService(List.of(new FaqService.SynonymGap(102L, "年假可以跨年使用吗", 1))),
                new PluginRegistry(List.of(multiPlugin(hits))),
                todo(Map.of("年假可以跨年吗", 6L)));

        List<SynonymGapController.GapView> views = controller.gaps(3, 20, 30).data();

        assertThat(views).hasSize(1);
        assertThat(views.get(0).suggestions())
                .extracting(SynonymGapController.Suggestion::question)
                .containsExactly("年假可以跨年吗");
        assertThat(views.get(0).suggestions().get(0).score()).isEqualTo(0.41);
    }

    @Test
    @DisplayName("同一句话被多次调用只留一条候选，取分数最高的一次")
    void dedupesSameQuestion() {
        asTenant();
        Map<String, FaqHit> hits = new HashMap<>();
        hits.put("云打印怎么配置", new FaqHit(101L, "打印机怎么连", "a", 0.34, "question"));
        hits.put("云打印怎么配置？", new FaqHit(101L, "打印机怎么连", "a", 0.36, "question"));
        SynonymGapController controller = new SynonymGapController(
                faqService(List.of(new FaqService.SynonymGap(101L, "打印机怎么连", 2))),
                new PluginRegistry(List.of(plugin(hits))),
                todo(Map.of("云打印怎么配置", 1L, "云打印怎么配置？", 1L)));

        List<SynonymGapController.GapView> views = controller.gaps(3, 20, 30).data();

        assertThat(views.get(0).suggestions()).hasSize(1);
        assertThat(views.get(0).suggestions().get(0).score()).isEqualTo(0.36);
    }

    @Test
    @DisplayName("已登记过的说法不再当候选：标准问题本身与现有同义问法都要剔掉")
    void dropsAlreadyKnownSuggestions() {
        asTenant();
        Map<String, FaqHit> hits = new HashMap<>();
        hits.put("打印机怎么连", new FaqHit(101L, "打印机怎么连", "a", 1D, "question"));
        hits.put("打印机连不上怎么办", new FaqHit(101L, "打印机怎么连", "a", 0.8D, "synonym"));
        hits.put("云打印怎么配置", new FaqHit(101L, "打印机怎么连", "a", 0.34D, "question"));
        FaqService service = mock(FaqService.class);
        when(service.synonymGapsByIds(eq(7L), anyCollection(), eq(3)))
                .thenReturn(Map.of(101L, new FaqService.SynonymGap(101L, "打印机怎么连", 2)));
        when(service.synonymsOfMany(eq(7L), anyCollection())).thenReturn(Map.of(101L, List.of("打印机连不上怎么办")));
        when(service.synonymGaps(7L, 3, 200)).thenReturn(List.of());
        SynonymGapController controller = new SynonymGapController(
                service,
                new PluginRegistry(List.of(plugin(hits))),
                todo(Map.of("打印机怎么连", 3L, "打印机连不上怎么办", 2L, "云打印怎么配置", 1L)));

        List<SynonymGapController.GapView> views = controller.gaps(3, 20, 30).data();

        assertThat(views.get(0).suggestions())
                .extracting(SynonymGapController.Suggestion::question)
                .containsExactly("云打印怎么配置");
    }

    @Test
    @DisplayName("先排序后截断：有候选的条目不会因为排在页外被丢掉")
    void truncatesAfterSorting() {
        asTenant();
        Map<String, FaqHit> hits = Map.of("入职带啥", new FaqHit(101L, "入职需要哪些材料", "a", 0.62, "question"));
        SynonymGapController controller = new SynonymGapController(
                faqService(List.of(
                        new FaqService.SynonymGap(103L, "年假可以跨年使用吗", 0),
                        new FaqService.SynonymGap(101L, "入职需要哪些材料", 0))),
                new PluginRegistry(List.of(plugin(hits))),
                todo(Map.of("入职带啥", 9L)));

        List<SynonymGapController.GapView> views = controller.gaps(3, 1, 30).data();

        assertThat(views).hasSize(1);
        assertThat(views.get(0).faqId()).isEqualTo(101L);
    }

    @Test
    @DisplayName("追加同义问法返回新增条数与当前总数")
    void appendReturnsAddedAndTotal() {
        asTenant();
        FaqService service = mock(FaqService.class);
        when(service.appendSynonyms(7L, 101L, List.of("入职带啥"), "admin")).thenReturn(1);
        when(service.synonymsOf(7L, 101L)).thenReturn(List.of("入职带啥", "报到材料"));
        SynonymGapController controller =
                new SynonymGapController(service, new PluginRegistry(List.of()), mock(FeedbackTodoQuery.class));

        SynonymGapController.AppendResult result = controller
                .append(101L, new SynonymGapController.SynonymRequest(List.of("入职带啥")))
                .data();

        assertThat(result.added()).isEqualTo(1);
        assertThat(result.total()).isEqualTo(2);
    }
}
