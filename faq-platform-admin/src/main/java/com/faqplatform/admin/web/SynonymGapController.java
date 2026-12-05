package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.pipeline.PluginRegistry;
import com.faqplatform.core.spi.SearchPlugin;
import com.faqplatform.core.text.TextNormalizer;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.faq.service.FaqService;
import com.faqplatform.statistic.FeedbackTodoQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 同义问法补全：找出「答案有、说法不够」的 FAQ，并用真实未命中问题做候选。
 *
 * <p>未命中待办解决的是「库里没有这条知识」，这里解决的是「库里有，但用户不这么问」。
 * 后者的成本低得多——不用写答案，只要把用户的实际说法挂到已有条目上。候选来自
 * {@code qa_call_log} 里真实没命中的问句，按与该 FAQ 的相似度排序，管理员只需判断「像不像」，
 * 不必凭空想别名叫什么。</p>
 *
 * <p>候选不会自动写入：字符相似度只负责排序，最终仍由人确认。自动并入会把两个不同的问题
 * 悄悄合成一条，回答错了比答不上来更难发现。</p>
 */
@Tag(name = "租户-FAQ", description = "FAQ 维护与检索辅助")
@SecurityRequirement(name = "admin-token")
@Validated
@RestController
@RequestMapping("/api/v1/tenant/faq")
public class SynonymGapController {

    private static final Logger log = LoggerFactory.getLogger(SynonymGapController.class);

    /** 候选相似度下限：低于这个分数的两个问句基本只是共享了「怎么办」这类骨架，没有参考价值。 */
    private static final double SUGGEST_FLOOR = 0.3D;

    /** 每条 FAQ 最多给出的候选数：够判断即可，列表太长反而没人看。 */
    private static final int MAX_SUGGESTIONS = 3;

    /**
     * 已经能命中的分数下限。
     *
     * <p>0.97 以上只剩「归一化后完全相等」这一种情况——标点、语气词、问句骨架不同，实质是同一句话。
     * 这种说法补进同义问法是重复登记，不补也已经答得上，所以不当候选。</p>
     */
    private static final double ALREADY_MATCHED = 0.97D;

    /** 参与比对的未命中问句上限。每条都要扫一遍租户索引，条数上限也是延迟上限。 */
    private static final int MISSED_SCAN = 150;

    /** 每个候选的召回深度：只要 top 5，调度目的是找归属不是找答案。 */
    private static final int SEARCH_TOP_K = 5;

    /**
     * 参与候选归属的缺口条目上限。
     *
     * <p>必须比返回条数大得多：候选是按「这条问句最像哪条 FAQ」倒挂上去的，先按页截断缺口集合，
     * 就只能给首页那几条挂候选，其余条目的真实未命中永远挂不上，列表退化成按 id 排的空壳。</p>
     */
    private static final int GAP_SCAN = 200;

    private final FaqService faqService;
    private final PluginRegistry pluginRegistry;
    private final FeedbackTodoQuery todoQuery;

    public SynonymGapController(FaqService faqService, PluginRegistry pluginRegistry,
                                FeedbackTodoQuery todoQuery) {
        this.faqService = faqService;
        this.pluginRegistry = pluginRegistry;
        this.todoQuery = todoQuery;
    }

    @Operation(summary = "同义问法缺口与候选",
            description = "返回已发布但同义问法少于 maxSynonyms 条的 FAQ，每个条目附带来自真实未命中问题的候选说法；"
                    + "候选需人工确认后通过 POST /{id}/synonyms 采纳")
    @GetMapping("/synonym-gaps")
    public ApiResponse<List<GapView>> gaps(
            @RequestParam(defaultValue = "3") @Min(1) @Max(20) int maxSynonyms,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit,
            @RequestParam(defaultValue = "30") @Min(1) @Max(90) int days) {
        long tenantId = TenantContext.requireTenantId();
        Map<Long, List<Suggestion>> candidates = candidates(tenantId, days);
        // 命中哪条 FAQ 事先不知道，按候选 id 直接回库确认是不是缺口，避免先取一页缺口再匹配
        Map<Long, FaqService.SynonymGap> confirmed = candidates.isEmpty()
                ? Map.of()
                : faqService.synonymGapsByIds(tenantId, candidates.keySet(), maxSynonyms);
        // 已登记过的说法不再当候选：否则点「采纳」只会得到「本来就已存在」，白跑一趟
        Map<Long, List<String>> known = confirmed.isEmpty()
                ? Map.of()
                : faqService.synonymsOfMany(tenantId, confirmed.keySet());
        List<GapView> views = new ArrayList<>(confirmed.size());
        for (FaqService.SynonymGap gap : confirmed.values()) {
            List<Suggestion> list = withoutKnown(gap, candidates.getOrDefault(gap.faqId(), List.of()),
                    known.get(gap.faqId()));
            views.add(new GapView(gap.faqId(), gap.question(), gap.synonymCount(), list));
        }
        // 有候选的排前面：没有候选的条目说明近期没人这么问，优先处理更值得处理的
        views.sort(Comparator.comparingInt((GapView view) -> view.suggestions().size()).reversed()
                .thenComparingInt(GapView::synonymCount)
                .thenComparing(GapView::faqId));
        // 候选不够填满一页时，用没人这么问过的缺口补齐
        if (views.size() < limit) {
            Set<Long> used = views.stream().map(GapView::faqId).collect(java.util.stream.Collectors.toSet());
            for (FaqService.SynonymGap gap : faqService.synonymGaps(tenantId, maxSynonyms, GAP_SCAN)) {
                if (views.size() >= limit) {
                    break;
                }
                if (used.add(gap.faqId())) {
                    views.add(new GapView(gap.faqId(), gap.question(), gap.synonymCount(), List.of()));
                }
            }
        }
        return ApiResponse.ok(views.size() > limit ? List.copyOf(views.subList(0, limit)) : views);
    }

    @Operation(summary = "追加同义问法",
            description = "只追加不覆盖，按归一化文本去重；单条 FAQ 上限 20 条，返回实际新增条数")
    @PostMapping("/{id}/synonyms")
    public ApiResponse<AppendResult> append(@PathVariable Long id,
                                            @Valid @RequestBody SynonymRequest request) {
        Long tenantId = TenantContext.requireTenantId();
        int added = faqService.appendSynonyms(tenantId, id, request.synonyms(), operator());
        int total = faqService.synonymsOf(tenantId, id).size();
        return ApiResponse.ok(new AppendResult(added, total));
    }

    /**
     * 把真实未命中问句挂到最接近的那条 FAQ 上。
     *
     * <p>召回深度只要 top 5，因为目的是「这句话最像哪条 FAQ」，而不是「有哪些候选」。这里不判断
     * 命中条目是不是缺口——缺口要按 id 回库确认，先在这里用页面数据过滤会把页外条目排除掉。</p>
     *
     * <p>未命中问句按最近被问取，不按次数：只被问过一次的新说法同样可以是漏掉的别名，
     * 按次数排会被高频老问题挤掉。</p>
     */
    private Map<Long, List<Suggestion>> candidates(long tenantId, int days) {
        Map<Long, List<Suggestion>> byFaq = new HashMap<>();
        List<FeedbackTodoQuery.MissedItem> missed = todoQuery.recentMissed(tenantId, days, MISSED_SCAN);
        for (FeedbackTodoQuery.MissedItem item : missed) {
            if (item.question() == null || item.question().isBlank()) {
                continue;
            }
            SearchRequest request = new SearchRequest(tenantId, item.question(), SEARCH_TOP_K, 0D, null,
                    TenantContext.traceId());
            for (SearchPlugin plugin : pluginRegistry.searchCandidates(request)) {
                try {
                    List<FaqHit> hits = plugin.search(request);
                    if (hits == null || hits.isEmpty()) {
                        continue;
                    }
                    // 逐条看 top 5：最像的那条可能已经补满同义问法，剩下的仍是同一条真实问句的候选
                    for (FaqHit hit : hits) {
                        if (hit.faqId() != null && hit.score() >= SUGGEST_FLOOR) {
                            byFaq.computeIfAbsent(hit.faqId(), key -> new ArrayList<>())
                                    .add(new Suggestion(item.question(), round(hit.score()), item.count()));
                        }
                    }
                    // 只用第一个有结果的插件：插件按优先级排列，后面的结果不改变结论
                    break;
                } catch (RuntimeException ex) {
                    log.warn("同义问法候选召回失败，插件={}，question={}", plugin.name(), item.question(), ex);
                }
            }
        }
        Map<Long, List<Suggestion>> result = new HashMap<>();
        for (Map.Entry<Long, List<Suggestion>> entry : byFaq.entrySet()) {
            // 同一句话被问过多次就是多条调用记录，按归一化文本去重，只留分数最高的那次
            Map<String, Suggestion> deduped = new LinkedHashMap<>();
            for (Suggestion suggestion : entry.getValue()) {
                deduped.merge(dedupeKey(suggestion.question()), suggestion,
                        (old, candidate) -> candidate.score() > old.score() ? candidate : old);
            }
            List<Suggestion> list = new ArrayList<>();
            for (Suggestion suggestion : deduped.values()) {
                // 先去重再判「是否已能命中」：同一句话可能同时以 1.0 和 0.6 命中同一条，留高的那条再判断
                if (suggestion.score() < ALREADY_MATCHED) {
                    list.add(suggestion);
                }
            }
            list.sort(Comparator.comparingDouble(Suggestion::score).reversed()
                    .thenComparing(Comparator.comparingLong(Suggestion::asks).reversed()));
            result.put(entry.getKey(), List.copyOf(list.subList(0, Math.min(MAX_SUGGESTIONS, list.size()))));
        }
        return result;
    }

    private static double round(double score) {
        return Math.round(score * 1000d) / 1000d;
    }

    /**
     * 去掉已经登记过的说法：标准问题本身、以及该 FAQ 现有的同义问法都不再作为候选。
     *
     * <p>未命中日志是历史数据，阈值调整或补齐之后，同一句话可能已经能命中；不筛掉这些，
     * 运营点「采纳」只会看到「本来就已存在」，会以为这个入口坏了。</p>
     */
    private static List<Suggestion> withoutKnown(FaqService.SynonymGap gap, List<Suggestion> list,
                                                 List<String> synonyms) {
        Set<String> known = new HashSet<>();
        known.add(dedupeKey(gap.question()));
        if (synonyms != null) {
            for (String synonym : synonyms) {
                known.add(dedupeKey(synonym));
            }
        }
        List<Suggestion> result = new ArrayList<>(list.size());
        for (Suggestion suggestion : list) {
            if (known.add(dedupeKey(suggestion.question()))) {
                result.add(suggestion);
            }
        }
        return result;
    }

    /**
     * 候选去重用的键：归一化后再去掉标点、符号与空白。
     *
     * <p>只去掉写法噪音，不做换词型同义合并——「云打印怎么配置」和「打印机怎么连」是两条候选，
     * 但「云打印怎么配置」和「云打印怎么配置？」是同一条。</p>
     */
    static String dedupeKey(String question) {
        if (question == null) {
            return "";
        }
        return TextNormalizer.normalize(question).replaceAll("[\\p{P}\\p{S}\\s]+", "");
    }

    private String operator() {
        TenantInfo info = TenantContext.get();
        return info == null || info.appId() == null ? "admin" : info.appId();
    }

    /**
     * @param faqId        FAQ 主键
     * @param question     标准问题
     * @param synonymCount 当前同义问法条数
     * @param suggestions  来自真实未命中问题的候选说法，按相似度倒序
     */
    public record GapView(Long faqId, String question, int synonymCount, List<Suggestion> suggestions) {
    }

    /**
     * @param question 用户真实问过的说法
     * @param score    与该 FAQ 的相似度，取值 [0,1]
     * @param asks     该说法在统计窗口内出现的次数
     */
    public record Suggestion(String question, double score, long asks) {
    }

    public record SynonymRequest(
            @NotEmpty @Size(max = 20) List<@NotBlank @Size(max = 200) String> synonyms) {
    }

    /**
     * @param added 本次新增条数（去重后）
     * @param total 该 FAQ 当前同义问法总数
     */
    public record AppendResult(int added, int total) {
    }
}
