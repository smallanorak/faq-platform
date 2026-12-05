package com.faqplatform.statistic;

import com.faqplatform.core.text.TextNormalizer;
import com.faqplatform.core.web.Limits;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 反馈待办：把「没答上」和「答了但不满意」的请求收敛成可处理的清单。
 */
public class FeedbackTodoQuery {

    /**
     * 未命中问题聚合。先在库里按原始写法分组（能走索引），再到内存里按归一化文本二次归并——
     * 库侧做不了「去标点 + 去语气词」，而这两类差异在客服输入里极常见。
     *
     * <p>依赖 V12 的 idx_call_fallback(tenant_id, source, created_at)。没有该索引时 source 过滤只能
     * 靠回表，优化器会退化成全表扫描：20 万行实测 71.4ms；有索引后走范围扫描只读单租户的
     * FALLBACK 行（实测 2031 行、8.3ms）。</p>
     *
     * <p>GROUP BY question 仍会产生临时表，但输入已从全表降到单租户的未命中行，代价可以忽略。
     * 多取 {@link #SCAN_FACTOR} 倍是因为归并会减少行数：只取 limit 行会让合并后的结果凑不够数。</p>
     */
    private static final String SQL_MISSED = "SELECT question, COUNT(1) AS cnt, MAX(created_at) AS last_at "
            + "FROM qa_call_log WHERE tenant_id = ? AND created_at >= ? AND source = 'FALLBACK' "
            + "AND question IS NOT NULL GROUP BY question ORDER BY cnt DESC LIMIT ?";

    /** 最近调用流：补别名页据此判断「这句话现在还有没有失败」。 */
    private static final String SQL_RECENT_CALLS = "SELECT question, source, created_at FROM qa_call_log "
            + "WHERE tenant_id = ? AND created_at >= ? AND question IS NOT NULL "
            + "ORDER BY created_at DESC, id DESC LIMIT ?";

    private static final String SQL_NEGATIVE = "SELECT f.trace_id, f.faq_id, f.remark, f.created_at, l.question "
            + "FROM faq_feedback f LEFT JOIN qa_call_log l "
            + "ON l.trace_id = f.trace_id AND l.tenant_id = f.tenant_id "
            + "WHERE f.tenant_id = ? AND f.created_at >= ? AND f.useful = 0 "
            + "ORDER BY f.id DESC LIMIT ?";

    /** 归并前多取几倍：合并会减少行数，只取 limit 行会导致合并后凑不够数。 */
    private static final int SCAN_FACTOR = 10;
    /** 单次扫描硬上限：宁可少合并，也不给低频管理端查询放大成整表扫描。 */
    private static final int MAX_SCAN = 500;
    /** 每个归并项最多保留的原始写法数：够运营看出差异即可，不把页面撑爆。 */
    private static final int MAX_VARIANTS = 5;

    private static final Pattern PUNCTUATION = Pattern.compile("[\\p{P}\\p{S}]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern TAIL_PARTICLE = Pattern.compile("[呢吗啊呀吧哦哈]+$");

    private final JdbcTemplate jdbcTemplate;

    public FeedbackTodoQuery(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<MissedItem> missed(Long tenantId, int days, int limit) {
        Timestamp since = since(days);
        int capped = Limits.limit(limit);
        int scan = Math.min(capped * SCAN_FACTOR, MAX_SCAN);
        List<MissedItem> raw = jdbcTemplate.query(
                SQL_MISSED,
                (rs, rowNum) -> {
                    Timestamp lastAt = rs.getTimestamp("last_at");
                    return new MissedItem(
                            rs.getString("question"),
                            rs.getLong("cnt"),
                            lastAt == null ? null : lastAt.toInstant(),
                            List.of());
                },
                tenantId,
                since,
                scan);
        return merge(raw, capped);
    }

    /**
     * 按「最近被问」取当前仍未命中的问题。
     *
     * <p>与 {@link #missed} 的区别在口径和排序：待办按次数排，优先处理高频缺口；补同义问法要的是
     * 新鲜说法，一次也算——按次数排会把只被问过一次的新问法挤出扫描窗口。</p>
     *
     * <p>判定依据是「这句话最近一次的调用结果」，不是「曾经有没有失败过」。补完别名或调整阈值后，
     * 同一句话可能已经能答上了；只要还按历史失败记录取，补别名页就会一直推荐已经登记过的说法，
     * 运营点「采纳」只会得到「本来就已存在」。所以这里倒序扫最近若干条调用，每个问法只保留
     * 最后一次的来源，非 FALLBACK 的整条丢弃。</p>
     */
    public List<MissedItem> recentMissed(Long tenantId, int days, int limit) {
        Timestamp since = since(days);
        int capped = Limits.limit(limit);
        int scan = Math.min(capped * 3, MAX_SCAN);
        Map<String, Recent> byQuestion = new LinkedHashMap<>();
        jdbcTemplate.query(
                SQL_RECENT_CALLS,
                rs -> {
                    // SQL 已按时间倒序：第一次见到的就是最后一次调用
                    String question = rs.getString("question");
                    String source = rs.getString("source");
                    Timestamp at = rs.getTimestamp("created_at");
                    Recent recent = byQuestion.get(question);
                    if (recent == null) {
                        recent = new Recent(question, source, at);
                        byQuestion.put(question, recent);
                    }
                    recent.count++;
                },
                tenantId,
                since,
                scan);
        List<MissedItem> result = new ArrayList<>();
        for (Recent recent : byQuestion.values()) {
            if ("FALLBACK".equals(recent.source)) {
                result.add(new MissedItem(
                        recent.question,
                        recent.count,
                        recent.lastAt == null ? null : recent.lastAt.toInstant(),
                        List.of()));
            }
        }
        return result.size() > capped ? List.copyOf(result.subList(0, capped)) : List.copyOf(result);
    }

    /** 最近一次调用的来源与累计次数。 */
    private static final class Recent {
        private final String question;
        private final String source;
        private final Timestamp lastAt;
        private long count;

        private Recent(String question, String source, Timestamp lastAt) {
            this.question = question;
            this.source = source;
            this.lastAt = lastAt;
        }
    }

    public List<NegativeItem> negative(Long tenantId, int days, int limit) {
        Timestamp since = since(days);
        return jdbcTemplate.query(
                SQL_NEGATIVE,
                (rs, rowNum) -> {
                    Timestamp createdAt = rs.getTimestamp("created_at");
                    long faqId = rs.getLong("faq_id");
                    // wasNull 必须紧跟 getLong 取走：后面任何一次 get* 都会把状态覆盖成那一列的结果，
                    // 先读 trace_id 再判断会把「未关联 FAQ」读成 0
                    boolean faqIdMissing = rs.wasNull();
                    return new NegativeItem(
                            rs.getString("trace_id"),
                            faqIdMissing ? null : faqId,
                            rs.getString("question"),
                            rs.getString("remark"),
                            createdAt == null ? null : createdAt.toInstant());
                },
                tenantId,
                since,
                Limits.limit(limit));
    }

    private Timestamp since(int days) {
        return Timestamp.valueOf(LocalDate.now()
                .minusDays(Limits.days(days, Limits.MAX_WINDOW_DAYS) - 1L)
                .atStartOfDay());
    }

    /**
     * 把原始写法归并成「同一个问题」。
     *
     * <p>只做确定性归并：标点、空白、句末语气词的差异不改变语义，合并不会误伤。
     * 换词型同义（「怎么」↔「如何」、「重置密码」↔「密码忘了」）**不合并**——
     * 那需要语义能力，靠字符相似度硬合并会把不同问题并成一个，运营照着转草稿就会漏问题。
     * 宁可多几行，不可合并错。</p>
     */
    static List<MissedItem> merge(List<MissedItem> raw, int limit) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        Map<String, Acc> merged = new LinkedHashMap<>();
        for (MissedItem item : raw) {
            String key = todoKey(item.question());
            if (key.isEmpty()) {
                continue;
            }
            merged.computeIfAbsent(key, k -> new Acc()).add(item);
        }
        List<MissedItem> result = new ArrayList<>(merged.size());
        for (Acc acc : merged.values()) {
            result.add(acc.toItem());
        }
        result.sort(Comparator.comparingLong(MissedItem::count)
                .reversed()
                .thenComparing(MissedItem::lastAt, Comparator.nullsLast(Comparator.reverseOrder())));
        return result.size() > limit ? List.copyOf(result.subList(0, limit)) : List.copyOf(result);
    }

    /**
     * 归并键：复用检索侧的归一化（全角转半角、压缩空白、小写），再去标点、去空白、去句末语气词。
     *
     * <p>与 {@link TextNormalizer#normalize} 的关系：那一步是召回口径，不能动（改了会影响
     * question_hash 与已有数据）；这里是在它之上再加一层更严格的「聚合口径」，只用于待办归并。</p>
     */
    static String todoKey(String question) {
        if (question == null || question.isBlank()) {
            return "";
        }
        String key = TextNormalizer.normalize(question);
        key = PUNCTUATION.matcher(key).replaceAll("");
        key = WHITESPACE.matcher(key).replaceAll("");
        return TAIL_PARTICLE.matcher(key).replaceAll("");
    }

    /** 同一个归并键下的累加器：代表写法取次数最多的那个，变体留几个够看出差异。 */
    private static final class Acc {

        private String label;
        private long labelCount;
        private long count;
        private Instant lastAt;
        private final List<String> variants = new ArrayList<>();

        void add(MissedItem item) {
            count += item.count();
            if (item.lastAt() != null && (lastAt == null || item.lastAt().isAfter(lastAt))) {
                lastAt = item.lastAt();
            }
            if (item.count() > labelCount) {
                labelCount = item.count();
                label = item.question();
            }
            if (variants.size() < MAX_VARIANTS && !variants.contains(item.question())) {
                variants.add(item.question());
            }
        }

        MissedItem toItem() {
            return new MissedItem(label, count, lastAt, variants);
        }
    }

    /**
     * 同一条未命中问题的聚合。
     *
     * @param question 代表写法（该组里出现次数最多的原始输入）
     * @param count    归并后的总次数
     * @param lastAt   组内最近一次出现的时刻
     * @param variants 组内出现过的原始写法，最多 5 个（含代表写法本身）
     */
    public record MissedItem(String question, long count, Instant lastAt, List<String> variants) {

        public MissedItem {
            variants = variants == null ? List.of() : List.copyOf(variants);
        }
    }

    /** 一条负反馈明细，关联原始请求 trace。 */
    public record NegativeItem(String traceId, Long faqId, String question, String remark, Instant createdAt) {}
}
