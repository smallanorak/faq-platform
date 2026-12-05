package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.pipeline.PluginRegistry;
import com.faqplatform.core.spi.SearchPlugin;
import com.faqplatform.core.web.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 未命中问题 → 最接近的 FAQ 候选。
 *
 * <p>未命中待办里堆积的都是「用户问了、系统答不上来」的问题。人工处理的老办法是凭记忆翻 FAQ 列表，
 * 猜哪一个条目该补同义问法。这里把召回插件用同一个阈值下限再跑一次，直接把「最接近的几条」摆出来——
 * 复用同一套字符二元组相似度，不额外引入模型，也不会因为「相似」而伪造答案：返回的是候选与分数，
 * 由管理员判断要不要合并。</p>
 *
 * <p>刻意把阈值放到 0：未命中的问题本来就不存在高分答案，要的是「相对最接近」，而不是「够格」。</p>
 */
@Tag(name = "租户-FAQ", description = "FAQ 维护与检索辅助")
@SecurityRequirement(name = "admin-token")
@Validated
@RestController
@RequestMapping("/api/v1/tenant/faq")
public class SimilarFaqController {

    private static final Logger log = LoggerFactory.getLogger(SimilarFaqController.class);

    /** 答案预览的截断长度：管理台只需要判断「是不是这条」，不需要全文。 */
    private static final int ANSWER_PREVIEW = 80;

    /** 阈值下限。0 表示不设门槛，由调用方按分数自行判断。 */
    private static final double NO_FLOOR = 0.0d;

    private final PluginRegistry pluginRegistry;

    public SimilarFaqController(PluginRegistry pluginRegistry) {
        this.pluginRegistry = pluginRegistry;
    }

    @Operation(summary = "为未命中问题找最接近的 FAQ",
            description = "返回候选与相似度分数，不是答案。分数低于 0.3 基本不可用，需人工确认。")
    @GetMapping("/similar")
    public ApiResponse<List<SimilarFaq>> similar(
            @RequestParam @NotBlank @Size(max = 200) String question,
            @RequestParam(defaultValue = "5") @Min(1) @Max(20) int limit) {
        long tenantId = TenantContext.requireTenantId();
        SearchRequest request = new SearchRequest(tenantId, question, limit, NO_FLOOR, null,
                TenantContext.traceId());
        for (SearchPlugin plugin : pluginRegistry.searchCandidates(request)) {
            try {
                List<FaqHit> hits = plugin.search(request);
                if (hits != null && !hits.isEmpty()) {
                    return ApiResponse.ok(dedupe(hits, limit).stream()
                            .map(SimilarFaq::of)
                            .toList());
                }
            } catch (RuntimeException ex) {
                // 单个插件故障不影响结论：按插件顺序继续尝试下一个，全部失败时返回空列表
                log.warn("相似 FAQ 召回失败，插件={}，question={}", plugin.name(), question, ex);
            }
        }
        return ApiResponse.ok(List.of());
    }

    /**
     * 同一 FAQ 的标准问题与同义问法可能同时命中，返回两条一样的条目只会让人以为有两条候选。
     * 召回结果已按分数倒序，按 faqId 保留第一条（即最高分）即可。
     */
    private static List<FaqHit> dedupe(List<FaqHit> hits, int limit) {
        Map<Long, FaqHit> byFaqId = new LinkedHashMap<>();
        for (FaqHit hit : hits) {
            byFaqId.putIfAbsent(hit.faqId(), hit);
            if (byFaqId.size() >= limit) {
                break;
            }
        }
        return List.copyOf(byFaqId.values());
    }

    /**
     * @param faqId        候选 FAQ 主键
     * @param question     该 FAQ 的标准问题
     * @param score        与待办问题的相似度，取值 [0,1]
     * @param matchedBy    命中方式：question / synonym / hybrid
     * @param answerPreview 答案前 80 字，便于人工确认是不是同一条
     */
    public record SimilarFaq(Long faqId, String question, double score, String matchedBy,
                             String answerPreview) {

        static SimilarFaq of(FaqHit hit) {
            String answer = hit.answer() == null ? "" : hit.answer();
            String preview = answer.length() > ANSWER_PREVIEW
                    ? answer.substring(0, ANSWER_PREVIEW) + "…"
                    : answer;
            return new SimilarFaq(hit.faqId(), hit.question(), round(hit.score()), hit.matchedBy(), preview);
        }

        private static double round(double score) {
            return Math.round(score * 1000d) / 1000d;
        }
    }
}
