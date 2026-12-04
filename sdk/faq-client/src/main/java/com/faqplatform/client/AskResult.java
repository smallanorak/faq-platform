package com.faqplatform.client;

import java.util.List;

/**
 * 一次提问的结果。
 *
 * @param source  {@code FAQ} 命中已有 FAQ / {@code GENERATED} 大模型生成 /
 *                {@code FALLBACK} 兜底 / {@code REJECTED} 被内容策略拦截
 * @param answer  可以直接展示给终端用户的文本
 * @param traceId 本次请求的追踪号；提交反馈时必须带上它，否则反馈无法回指到这次问答
 * @param costMs  服务端处理耗时（毫秒），不含网络时间
 * @param hits    召回明细，按分值降序；没有命中时为空列表（不会返回 {@code null}）
 */
public record AskResult(String source, String answer, String traceId, long costMs, List<Hit> hits) {

    public AskResult {
        // 统一成空列表，调用方不用到处判空
        hits = hits == null ? List.of() : List.copyOf(hits);
    }

    /** 是否直接命中了已有 FAQ（而不是生成或兜底）。 */
    public boolean hitFaq() {
        return "FAQ".equals(source);
    }

    /** 是否落到了兜底话术——这类问题就是管理台「未命中待办」要处理的对象。 */
    public boolean fallback() {
        return "FALLBACK".equals(source);
    }
}
