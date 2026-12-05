package com.faqplatform.faq.service;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.web.EnumParams;
import com.faqplatform.core.web.Limits;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.faq.repository.FaqRowMapper;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * FAQ 只读查询服务：把分页、关键词、标签、状态留痕、同义问法批量读取等查询职责从
 * {@link FaqService} 中拆出，写路径与状态流转仍留在 {@code FaqService}。
 *
 * <p>本类不做事务、不发事件、不改状态，因此可独立单测，也不依赖任何写服务。
 * 返回的视图类型（{@link FaqService.StatusActors} / {@link FaqService.TagCount}）保持
 * 在 {@code FaqService} 内，避免破坏既有调用方的类型引用。</p>
 */
public class FaqQueryService {

    private static final String COLUMNS =
            "id, tenant_id, question, answer, answer_type, category_id, tags, weight, status, effective_from, effective_to";

    private static final String SQL_FIND =
            "SELECT " + COLUMNS + " FROM faq_item WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_COUNT = "SELECT COUNT(1) FROM faq_item WHERE tenant_id = ? AND deleted = 0";

    private static final String SQL_STATUS_ACTORS = "SELECT submitted_by, submitted_at, published_by, published_at "
            + "FROM faq_item WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_ALL_TAGS =
            "SELECT tags FROM faq_item " + "WHERE tenant_id = ? AND deleted = 0 AND tags IS NOT NULL AND tags <> ''";

    private static final String SQL_SYNONYMS = "SELECT synonym FROM faq_synonym "
            + "WHERE tenant_id = ? AND faq_id = ? AND deleted = 0 ORDER BY sort_no, id";

    /** 关联问题 id：只取未删除，按 sort_no 排序保证展示顺序稳定。 */
    private static final String SQL_RELATED_IDS = "SELECT related_faq_id FROM faq_related "
            + "WHERE tenant_id = ? AND faq_id = ? AND deleted = 0 ORDER BY sort_no, id";

    /** 批量取同义问法：占位符个数由调用方按 id 个数拼出，id 走预编译参数。 */
    private static final String SQL_SYNONYMS_BY_IDS = "SELECT faq_id, synonym FROM faq_synonym "
            + "WHERE tenant_id = ? AND deleted = 0 AND faq_id IN (%s) ORDER BY faq_id, sort_no, id";

    /** 同义问法缺口：已发布且别名不足的 FAQ。走 idx_tenant_faq(tenant_id, faq_id, deleted) 的关联。 */
    private static final String SQL_SYNONYM_GAPS = "SELECT f.id, f.question, COUNT(s.id) AS synonym_count "
            + "FROM faq_item f LEFT JOIN faq_synonym s "
            + "ON s.tenant_id = f.tenant_id AND s.faq_id = f.id AND s.deleted = 0 "
            + "WHERE f.tenant_id = ? AND f.status = 'PUBLISHED' AND f.deleted = 0 "
            + "GROUP BY f.id, f.question HAVING COUNT(s.id) < ? "
            + "ORDER BY COUNT(s.id) ASC, f.id ASC LIMIT ?";

    /** 按 id 反查缺口：占位符数量由调用方按 id 个数拼出来，id 本身走预编译参数。 */
    private static final String SQL_SYNONYM_GAPS_BY_IDS = "SELECT f.id, f.question, COUNT(s.id) AS synonym_count "
            + "FROM faq_item f LEFT JOIN faq_synonym s "
            + "ON s.tenant_id = f.tenant_id AND s.faq_id = f.id AND s.deleted = 0 "
            + "WHERE f.tenant_id = ? AND f.status = 'PUBLISHED' AND f.deleted = 0 AND f.id IN (%s) "
            + "GROUP BY f.id, f.question HAVING COUNT(s.id) < ?";

    /** 按 id 反查缺口时的 in 列表上限：候选来自一次未命中扫描，正常远小于这个数。 */
    private static final int MAX_GAP_LOOKUP = 500;

    private final JdbcTemplate jdbcTemplate;

    public FaqQueryService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<FaqDoc> find(Long tenantId, Long faqId) {
        List<FaqDoc> docs = jdbcTemplate.query(SQL_FIND, FaqRowMapper.INSTANCE, tenantId, faqId);
        return docs.isEmpty() ? Optional.empty() : Optional.of(docs.get(0));
    }

    public FaqDoc require(Long tenantId, Long faqId) {
        return find(tenantId, faqId).orElseThrow(() -> new BizException(ErrorCode.FAQ_NOT_FOUND));
    }

    public long countByTenant(Long tenantId) {
        Long count = jdbcTemplate.queryForObject(SQL_COUNT, Long.class, tenantId);
        return count == null ? 0L : count;
    }

    public PageResult<FaqDoc> page(Long tenantId, String status, int page, int size) {
        return page(tenantId, status, null, null, null, page, size);
    }

    public PageResult<FaqDoc> page(Long tenantId, String status, String keyword, Long categoryId, int page, int size) {
        return page(tenantId, status, keyword, categoryId, null, page, size);
    }

    /**
     * 分页查询，支持状态、关键词、分类与标签四个可选过滤条件。
     *
     * <p>{@code keyword} 同时匹配问题与答案（子串、大小写不敏感由库的排序规则决定），
     * 会把 {@code %}、{@code _} 转义后再拼 LIKE，避免用户输入被当成通配符。
     * 子串匹配用不上索引，适用于单租户千级 FAQ；上万级应改用全文索引或搜索引擎插件。</p>
     *
     * <p>{@code tag} 按「逗号分隔标签」的边界匹配，覆盖首、中、尾、唯一四种位置，
     * 不用 {@code FIND_IN_SET}（H2 不支持），也不改 tags 存储格式（导入导出与召回侧都依赖现格式）。</p>
     */
    public PageResult<FaqDoc> page(
            Long tenantId, String status, String keyword, Long categoryId, String tag, int page, int size) {
        int safePage = Limits.page(page);
        int safeSize = Limits.size(size);
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ? AND deleted = 0");
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        FaqDoc.Status statusFilter = EnumParams.parse(FaqDoc.Status.class, status, "status");
        if (statusFilter != null) {
            where.append(" AND status = ?");
            params.add(statusFilter.name());
        }
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + escapeLike(keyword.trim()) + "%";
            // 转义符用 '!' 而不是反斜杠：反斜杠在 MySQL 是字符串转义符、在 H2 是普通字符，
            // 写 '\\' 两种库语义不同，单测与生产会分叉；'!' 在两者里都只是一个普通字符
            where.append(" AND (question LIKE ? ESCAPE '!' OR answer LIKE ? ESCAPE '!')");
            params.add(like);
            params.add(like);
        }
        if (categoryId != null) {
            where.append(" AND category_id = ?");
            params.add(categoryId);
        }
        if (tag != null && !tag.isBlank()) {
            String raw = tag.trim();
            String escaped = escapeLike(raw);
            where.append(" AND (tags = ? OR tags LIKE ? ESCAPE '!'"
                    + " OR tags LIKE ? ESCAPE '!' OR tags LIKE ? ESCAPE '!')");
            params.add(raw);
            params.add(escaped + ",%");
            params.add("%," + escaped + ",%");
            params.add("%," + escaped);
        }
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(1) FROM faq_item" + where, Long.class, params.toArray());
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add((safePage - 1) * safeSize);
        List<FaqDoc> records = jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM faq_item" + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                FaqRowMapper.INSTANCE,
                pageParams.toArray());
        return PageResult.of(total == null ? 0 : total, safePage, safeSize, records);
    }

    /**
     * 「谁提交、谁发布」——只回最近一次，历史流转在 {@code faq_version} 与 {@code audit_log}。
     * <p>四态机不限制「提交人 = 审核人」：当前无账号体系，同一个人可以把 DRAFT 推到 PUBLISHED。
     * 该接口回答「是不是同一人」，不负责拦截。</p>
     */
    public FaqService.StatusActors statusActors(Long tenantId, Long faqId) {
        return jdbcTemplate.query(
                SQL_STATUS_ACTORS,
                rs -> {
                    if (!rs.next()) {
                        throw new BizException(ErrorCode.FAQ_NOT_FOUND);
                    }
                    Timestamp submittedAt = rs.getTimestamp("submitted_at");
                    Timestamp publishedAt = rs.getTimestamp("published_at");
                    return new FaqService.StatusActors(
                            rs.getString("submitted_by"),
                            submittedAt == null ? null : submittedAt.toInstant(),
                            rs.getString("published_by"),
                            publishedAt == null ? null : publishedAt.toInstant());
                },
                tenantId,
                faqId);
    }

    public List<String> synonymsOf(Long tenantId, Long faqId) {
        return jdbcTemplate.queryForList(SQL_SYNONYMS, String.class, tenantId, faqId);
    }

    /**
     * 批量取同义问法，用于一次判断多条候选里哪些已经登记过。
     *
     * <p>逐条 {@link #synonymsOf} 也能做，但一页几十条 FAQ 就是几十次往返；管理端补别名是批量动作，
     * 一次取完更省事。</p>
     */
    public Map<Long, List<String>> synonymsOfMany(Long tenantId, Collection<Long> faqIds) {
        if (faqIds == null || faqIds.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = faqIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .limit(MAX_GAP_LOOKUP)
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        List<Object> args = new ArrayList<>(ids.size() + 1);
        args.add(tenantId);
        args.addAll(ids);
        Map<Long, List<String>> result = new HashMap<>(ids.size() * 2);
        jdbcTemplate.query(
                SQL_SYNONYMS_BY_IDS.formatted(placeholders),
                rs -> {
                    result.computeIfAbsent(rs.getLong("faq_id"), key -> new ArrayList<>())
                            .add(rs.getString("synonym"));
                },
                args.toArray());
        return result;
    }

    /**
     * 租户标签云：扫本租户未删除条目，按出现次数倒序返回。
     *
     * <p>不单独建标签表：标签是 FAQ 的从属属性，独立表要引入增删同步与孤儿清理，
     * 而单租户万级以内一次全扫代价可接受（只取 tags 一列）。量级上来后再换标签表。</p>
     */
    /** 命中 FAQ 后推荐的关联问题，按维护顺序返回（已过滤不存在与软删的条目）。 */
    public List<FaqDoc> relatedOf(Long tenantId, Long faqId) {
        List<Long> ids = jdbcTemplate.queryForList(SQL_RELATED_IDS, Long.class, tenantId, faqId);
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Long, FaqDoc> byId = new HashMap<>();
        for (FaqDoc doc : findByIds(tenantId, ids)) {
            byId.put(doc.id(), doc);
        }
        List<FaqDoc> ordered = new ArrayList<>(ids.size());
        for (Long id : ids) {
            FaqDoc doc = byId.get(id);
            if (doc != null) {
                ordered.add(doc);
            }
        }
        return ordered;
    }

    private List<FaqDoc> findByIds(Long tenantId, List<Long> ids) {
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        List<Object> args = new ArrayList<>(ids.size() + 1);
        args.add(tenantId);
        args.addAll(ids);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM faq_item WHERE tenant_id = ? AND deleted = 0 AND id IN (" + placeholders
                        + ")",
                FaqRowMapper.INSTANCE,
                args.toArray());
    }

    public List<FaqService.TagCount> tags(Long tenantId) {
        Map<String, Integer> counter = new HashMap<>();
        for (String raw : jdbcTemplate.queryForList(SQL_ALL_TAGS, String.class, tenantId)) {
            for (String tag : splitTags(raw)) {
                counter.merge(tag, 1, Integer::sum);
            }
        }
        return counter.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue()
                        .reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .map(entry -> new FaqService.TagCount(entry.getKey(), entry.getValue()))
                .toList();
    }

    /** 供导入服务使用：按问题指纹查找已有条目。 */
    public Optional<Long> findIdByQuestion(Long tenantId, String question) {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM faq_item WHERE tenant_id = ? AND question_hash = ? AND deleted = 0",
                Long.class,
                tenantId,
                FaqService.hash(question));
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.get(0));
    }

    /**
     * 供批量导入使用：一次查出这批问题里已经存在的条目，返回「问题文本 → FAQ id」。
     *
     * <p>把逐行 {@code findIdByQuestion} 的 N 次往返压成 1 次，是导入提速的主要手段。
     * 只扫当前租户未删除的行，按 question_hash 在内存里比对，不构造超长 IN 列表，
     * 因此不受 MySQL 参数个数与包大小限制。</p>
     */
    public Map<String, Long> idsByQuestion(Long tenantId, Collection<String> questions) {
        if (questions == null || questions.isEmpty()) {
            return Map.of();
        }
        Map<String, String> hashToQuestion = new HashMap<>(questions.size() * 2);
        for (String question : questions) {
            if (question != null && !question.isBlank()) {
                hashToQuestion.put(FaqService.hash(question), question);
            }
        }
        if (hashToQuestion.isEmpty()) {
            return Map.of();
        }
        Map<String, Long> result = new HashMap<>(hashToQuestion.size());
        jdbcTemplate.query(
                "SELECT id, question_hash FROM faq_item WHERE tenant_id = ? AND deleted = 0",
                rs -> {
                    String matched = hashToQuestion.get(rs.getString("question_hash"));
                    if (matched != null) {
                        result.put(matched, rs.getLong("id"));
                    }
                },
                tenantId);
        return result;
    }

    /**
     * 已发布且同义问法少于 {@code maxSynonyms} 条的 FAQ，按缺口从小到大返回。
     * 只取已发布的：草稿和待审条目还没进索引，补了也不影响线上召回。
     */
    public List<FaqService.SynonymGap> synonymGaps(Long tenantId, int maxSynonyms, int limit) {
        if (maxSynonyms <= 0 || limit <= 0) {
            return List.of();
        }
        return jdbcTemplate.query(
                SQL_SYNONYM_GAPS,
                (rs, rowNum) -> new FaqService.SynonymGap(
                        rs.getLong("id"), rs.getString("question"), rs.getInt("synonym_count")),
                tenantId,
                maxSynonyms,
                limit);
    }

    /**
     * 按 id 批量确认缺口：只返回「已发布 + 同义问法少于 {@code maxSynonyms}」的那部分。
     *
     * <p>候选是从未命中问句反查出来的，命中哪条 FAQ 事先并不知道，不能先用 {@link #synonymGaps}
     * 取一页再去匹配——被截断在页外的条目永远等不到候选。这里按候选 id 直接问库，命中几条查几条。</p>
     */
    public Map<Long, FaqService.SynonymGap> synonymGapsByIds(Long tenantId, Collection<Long> faqIds, int maxSynonyms) {
        if (faqIds == null || faqIds.isEmpty() || maxSynonyms <= 0) {
            return Map.of();
        }
        List<Long> ids = faqIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .limit(MAX_GAP_LOOKUP)
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        String sql = SQL_SYNONYM_GAPS_BY_IDS.formatted(placeholders);
        List<Object> args = new ArrayList<>(ids.size() + 2);
        args.add(tenantId);
        args.addAll(ids);
        args.add(maxSynonyms);
        Map<Long, FaqService.SynonymGap> result = new HashMap<>(ids.size() * 2);
        jdbcTemplate.query(
                sql,
                rs -> {
                    FaqService.SynonymGap gap = new FaqService.SynonymGap(
                            rs.getLong("id"), rs.getString("question"), rs.getInt("synonym_count"));
                    result.put(gap.faqId(), gap);
                },
                args.toArray());
        return result;
    }

    /** LIKE 模式转义：先把转义符自身翻倍，再转 {@code %} 与 {@code _}。 */
    private static String escapeLike(String raw) {
        return raw.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private static List<String> splitTags(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(tag -> !tag.isEmpty())
                .toList();
    }
}
