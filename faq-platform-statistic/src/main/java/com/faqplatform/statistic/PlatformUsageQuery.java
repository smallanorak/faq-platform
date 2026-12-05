package com.faqplatform.statistic;

import com.faqplatform.core.web.Limits;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 平台端跨租户用量视图：一次回答「各租户这段时间用了多少、命中率如何、还占着多少条 FAQ」。
 *
 * <p>租户侧 {@code /api/v1/tenant/stat/**} 只能看自己，运营要看全局就得逐个租户点一遍，
 * 租户一多就没法用了。这里按租户号一次 GROUP BY 出全部结果。</p>
 *
 * <p>口径取明细表 {@code qa_call_log}，与租户侧概览保持一致（含今天，不依赖聚合任务是否跑过）。
 * 代价是全表窗口扫描：单租户 20 万行时约百毫秒，平台端低频调用可接受；
 * 若单实例日志到千万级，应改为「历史读 qa_stat_daily + 今天读明细」的两段式，
 * 与 {@link QaStatOverview} 完全同构，届时只需要替换本类内部的取数方法。</p>
 */
public class PlatformUsageQuery {

    private static final String SQL_TENANTS = "SELECT id, code, name, status FROM tenant WHERE deleted = 0 ORDER BY id";

    // 列别名用 generated_count：MySQL 26 把 GENERATED 列为保留字，直接写 AS generated 会报 1064
    private static final String SQL_CALLS = "SELECT tenant_id, COUNT(1) AS total, "
            + "COALESCE(SUM(CASE WHEN source = 'FAQ' THEN 1 ELSE 0 END), 0) AS faq_hits, "
            + "COALESCE(SUM(CASE WHEN source = 'FALLBACK' THEN 1 ELSE 0 END), 0) AS fallbacks, "
            + "COALESCE(SUM(CASE WHEN source = 'GENERATED' THEN 1 ELSE 0 END), 0) AS generated_count, "
            + "COALESCE(SUM(CASE WHEN source = 'REJECTED' THEN 1 ELSE 0 END), 0) AS rejected, "
            + "COALESCE(SUM(cost_ms), 0) AS cost_sum, "
            + "COALESCE(SUM(prompt_tokens), 0) AS prompt_tokens, "
            + "COALESCE(SUM(completion_tokens), 0) AS completion_tokens "
            + "FROM qa_call_log WHERE created_at >= ? GROUP BY tenant_id";

    private static final String SQL_FAQ_COUNTS =
            "SELECT tenant_id, COUNT(1) AS cnt FROM faq_item WHERE deleted = 0 GROUP BY tenant_id";

    private final JdbcTemplate jdbcTemplate;

    public PlatformUsageQuery(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * @param days 统计窗口天数（含今天），越界会被压到 [1, Limits.MAX_WINDOW_DAYS]
     */
    public Report report(int days) {
        int safeDays = Limits.days(days, Limits.MAX_WINDOW_DAYS);
        LocalDateTime since =
                LocalDateTime.now().toLocalDate().minusDays(safeDays - 1L).atStartOfDay();

        Map<Long, long[]> calls = new HashMap<>();
        jdbcTemplate.query(
                SQL_CALLS,
                rs -> {
                    calls.put(rs.getLong("tenant_id"), new long[] {
                        rs.getLong("total"), rs.getLong("faq_hits"), rs.getLong("fallbacks"),
                        rs.getLong("generated_count"), rs.getLong("rejected"), rs.getLong("cost_sum"),
                        rs.getLong("prompt_tokens"), rs.getLong("completion_tokens")
                    });
                },
                Timestamp.valueOf(since));

        Map<Long, Long> faqCounts = new HashMap<>();
        jdbcTemplate.query(SQL_FAQ_COUNTS, rs -> {
            faqCounts.put(rs.getLong("tenant_id"), rs.getLong("cnt"));
        });

        List<TenantUsage> tenants = new ArrayList<>();
        jdbcTemplate.query(SQL_TENANTS, rs -> {
            Long tenantId = rs.getLong("id");
            long[] stat = calls.getOrDefault(tenantId, new long[] {0, 0, 0, 0, 0, 0, 0, 0});
            long total = stat[0];
            long faqHits = stat[1];
            long rejected = stat[4];
            long effective = Math.max(total - rejected, 0);
            double hitRate = effective == 0 ? 0D : round(faqHits * 1D / effective);
            double avgCostMs = total == 0 ? 0D : round(stat[5] * 1D / total);
            tenants.add(new TenantUsage(
                    tenantId,
                    rs.getString("code"),
                    rs.getString("name"),
                    rs.getString("status"),
                    faqCounts.getOrDefault(tenantId, 0L),
                    total,
                    faqHits,
                    stat[2],
                    stat[3],
                    rejected,
                    stat[6],
                    stat[7],
                    hitRate,
                    avgCostMs));
        });

        return new Report(safeDays, since, tenants);
    }

    private static double round(double value) {
        return Math.round(value * 10000D) / 10000D;
    }

    /**
     * @param days  实际生效的窗口天数
     * @param since 窗口起点（含）
     * @param tenants 按租户号升序
     */
    public record Report(int days, LocalDateTime since, List<TenantUsage> tenants) {}

    /**
     * @param tenantId  租户号
     * @param code      租户编码
     * @param name      租户名称
     * @param status    租户状态（ENABLED / DISABLED）
     * @param faqCount  当前未删除的 FAQ 条数
     * @param total     窗口内调用次数
     * @param faqHits   FAQ 直接命中次数
     * @param fallbacks 未命中转兜底次数
     * @param generated 模型生成次数（`source=GENERATED`）
     * @param rejected  被安全策略拒绝次数
     * @param promptTokens     提示词 token 合计；非生成请求不计
     * @param completionTokens 生成 token 合计；服务端未回传用量时不计
     * @param hitRate   命中率 = faqHits / (total - rejected)
     * @param avgCostMs 平均耗时
     */
    public record TenantUsage(
            Long tenantId,
            String code,
            String name,
            String status,
            long faqCount,
            long total,
            long faqHits,
            long fallbacks,
            long generated,
            long rejected,
            long promptTokens,
            long completionTokens,
            double hitRate,
            double avgCostMs) {}
}
