package com.faqplatform.filter.sensitive;

import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.text.Csv;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 租户敏感词管理：分页、增删改、导入（先预览后确认）、模板统计。
 *
 * <p>平台模板词（tenant_id=0）只读，租户只能维护自己的词；所有写操作都清一次词库缓存，
 * 避免「刚加完词不生效」的错觉。</p>
 */
public class SensitiveWordAdminService {

    /** 类别与前端筛选保持一致，新增类别只改这里与文档。 */
    public static final List<String> CATEGORIES =
            List.of("ILLEGAL", "POLITICAL", "PORN", "VIOLENCE", "ABUSE", "INSULT", "AD", "PRIVACY");

    public static final List<String> ACTIONS = List.of("BLOCK", "MASK", "WARN", "ALLOW");

    private static final int MAX_WORD_LENGTH = 64;

    private static final int MAX_WORDS_PER_TENANT = 5000;

    private static final int MAX_CHECK_HITS = 50;

    private final JdbcTemplate jdbc;

    private final JdbcSensitiveWordStore store;

    private final ApplicationEventPublisher events;

    public SensitiveWordAdminService(
            JdbcTemplate jdbc, JdbcSensitiveWordStore store, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.store = store;
        this.events = events;
    }

    public Page list(long tenantId, String category, String keyword, int page, int size) {
        return query(tenantId, category, keyword, page, size);
    }

    /**
     * 平台内置词库分页（tenant_id = 0），只读，供管理台查看生效词库覆盖了什么。
     *
     * <p>与 {@link #list} 同构，只是固定看平台层；返回原文，便于运营核对误杀，
     * 对外接口（check / 门户）仍保持首字打码的口径。</p>
     */
    public Page listPlatform(String category, String keyword, int page, int size) {
        return query(0L, category, keyword, page, size);
    }

    /** 词库概况：平台内置总量、类别分布、本租户自建量与当前生效量。 */
    public SummaryView summary(long tenantId) {
        TemplateView template = template();
        return new SummaryView(
                template.total(),
                template.counts(),
                count(tenantId),
                store.effective(tenantId).size(),
                template.versions());
    }

    private Page query(long tenantId, String category, String keyword, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        StringBuilder where = new StringBuilder("WHERE tenant_id = ? AND deleted = 0");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        if (category != null && !category.isBlank()) {
            where.append(" AND category = ?");
            args.add(category.trim().toUpperCase(Locale.ROOT));
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND word LIKE ?");
            args.add("%" + keyword.trim() + "%");
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM sensitive_word " + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(safeSize);
        pageArgs.add((safePage - 1) * safeSize);
        List<WordView> items = jdbc.query(
                "SELECT id, word, category, action, source, enabled, created_at, updated_at FROM sensitive_word "
                        + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> new WordView(
                        rs.getLong("id"),
                        rs.getString("word"),
                        rs.getString("category"),
                        rs.getString("action"),
                        rs.getString("source"),
                        rs.getBoolean("enabled"),
                        toInstant(rs.getTimestamp("created_at")),
                        toInstant(rs.getTimestamp("updated_at"))),
                pageArgs.toArray());
        return new Page(items, total == null ? 0 : total, safePage, safeSize);
    }

    public WordView create(long tenantId, String word, String category, String action, Long userId) {
        return create(tenantId, word, category, action, userId, operatorOf(userId));
    }

    /** 管理台没有门户用户号，操作人直接传令牌上的显示名。 */
    public WordView create(long tenantId, String word, String category, String action, Long userId, String operator) {
        String normalized = requireWord(word);
        String safeCategory = requireCategory(category);
        String safeAction = requireAction(action);
        if (exists(tenantId, normalized)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "该词已存在");
        }
        long current = count(tenantId);
        if (current >= MAX_WORDS_PER_TENANT) {
            throw new BizException(ErrorCode.BIL_QUOTA_EXCEEDED, "敏感词上限 " + MAX_WORDS_PER_TENANT + " 条，请分批清理");
        }
        jdbc.update(
                "INSERT INTO sensitive_word (tenant_id, word, word_hash, category, action, source, enabled, "
                        + "created_by, updated_by) VALUES (?, ?, ?, ?, ?, 'MANUAL', 1, ?, ?)",
                tenantId,
                normalized,
                hash(normalized),
                safeCategory,
                safeAction,
                userId,
                userId);
        store.invalidate(tenantId);
        publish("SENSITIVE_WORD_CREATE", tenantId, "word=" + normalized + ", action=" + safeAction, operator);
        return find(tenantId, null, normalized);
    }

    public WordView update(long tenantId, long id, String category, String action, Boolean enabled, Long userId) {
        return update(tenantId, id, category, action, enabled, userId, operatorOf(userId));
    }

    public WordView update(
            long tenantId, long id, String category, String action, Boolean enabled, Long userId, String operator) {
        Map<String, Object> current = requireOwned(tenantId, id);
        String safeCategory = category == null ? String.valueOf(current.get("category")) : requireCategory(category);
        String safeAction = action == null ? String.valueOf(current.get("action")) : requireAction(action);
        boolean safeEnabled = enabled == null ? toBoolean(current.get("enabled")) : enabled;
        jdbc.update(
                "UPDATE sensitive_word SET category = ?, action = ?, enabled = ?, updated_by = ? "
                        + "WHERE id = ? AND tenant_id = ? AND deleted = 0",
                safeCategory,
                safeAction,
                safeEnabled,
                userId,
                id,
                tenantId);
        store.invalidate(tenantId);
        publish("SENSITIVE_WORD_UPDATE", tenantId, "id=" + id + ", action=" + safeAction, operator);
        return find(tenantId, id, null);
    }

    public void delete(long tenantId, long id, Long userId) {
        delete(tenantId, id, userId, operatorOf(userId));
    }

    public void delete(long tenantId, long id, Long userId, String operator) {
        requireOwned(tenantId, id);
        jdbc.update(
                "UPDATE sensitive_word SET deleted = 1, updated_by = ? WHERE id = ? AND tenant_id = ? AND deleted = 0",
                userId,
                id,
                tenantId);
        store.invalidate(tenantId);
        publish("SENSITIVE_WORD_DELETE", tenantId, "id=" + id, operator);
    }

    /** 导入模板（CSV 三列）：说明与示例整行以 # 注释，原样上传得到 0 条。 */
    public String importTemplateCsv() {
        StringBuilder builder = new StringBuilder(Csv.BOM).append("word,category,action\n");
        builder.append(Csv.comment("每行一个词，或 word,category,action 三列；词条最长 64 字，同租户重复词自动跳过"))
                .append('\n');
        builder.append(Csv.comment("类别：ILLEGAL 违法违规 / POLITICAL 涉政 / PORN 色情低俗 / VIOLENCE 暴力自伤 / "
                        + "ABUSE 辱骂攻击 / INSULT 粗口 / AD 广告与极限词 / PRIVACY 隐私信息"))
                .append('\n');
        builder.append(Csv.comment("动作：BLOCK 直接拒答 / MASK 打码后继续 / WARN 仅记风险 / ALLOW 白名单（优先放行）"))
                .append('\n');
        builder.append(Csv.comment("类别或动作留空时按 ILLEGAL、BLOCK 处理；单租户上限 " + MAX_WORDS_PER_TENANT + " 条"))
                .append('\n');
        builder.append(Csv.comment("示例（去掉行首 # 即可使用）：")).append('\n');
        builder.append(Csv.comment("最便宜,AD,MASK")).append('\n');
        return builder.toString();
    }

    /** 导入模板（TXT 每行一词）：不带类别与动作，落库按 ILLEGAL + BLOCK。 */
    public String importTemplateTxt() {
        StringBuilder builder = new StringBuilder(Csv.BOM);
        builder.append("# 每行一个词，不要逗号；# 开头的行与空行会被忽略\n");
        builder.append("# 用这个格式导入的词统一按 ILLEGAL 类别、BLOCK 动作保存\n");
        builder.append("# 需要指定类别或动作，请下载 CSV 模板\n");
        builder.append("# 示例（去掉行首 # 即可使用）：\n");
        builder.append("# 最便宜\n");
        return builder.toString();
    }

    /**
     * 导入：preview=true 只解析并返回将导入/跳过多少，不写库、不写导入记录。
     * txt 每行一词（# 注释）；csv 为 {@code word,category,action}，允许带表头。
     */
    public ImportResult importWords(long tenantId, String filename, List<String> lines, Long userId, boolean preview) {
        List<String[]> parsed = parse(lines);
        int total = parsed.size();
        Set<String> existing = new HashSet<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT word_hash FROM sensitive_word WHERE tenant_id = ? AND deleted = 0", tenantId)) {
            existing.add(String.valueOf(row.get("word_hash")));
        }
        long current = count(tenantId);
        List<String[]> accepted = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String[] item : parsed) {
            String word = item[0];
            String hash = hash(word);
            if (existing.contains(hash) || !seen.add(hash)) {
                continue;
            }
            if (current + accepted.size() >= MAX_WORDS_PER_TENANT) {
                errors.add("超过上限 " + MAX_WORDS_PER_TENANT + " 条，后续行未导入");
                break;
            }
            accepted.add(item);
        }
        if (!preview && !accepted.isEmpty()) {
            for (String[] item : accepted) {
                jdbc.update(
                        "INSERT INTO sensitive_word (tenant_id, word, word_hash, category, action, source, enabled, "
                                + "created_by, updated_by) VALUES (?, ?, ?, ?, ?, 'IMPORT', 1, ?, ?)",
                        tenantId,
                        item[0],
                        hash(item[0]),
                        item[1],
                        item[2],
                        userId,
                        userId);
            }
            int skipped = total - accepted.size();
            jdbc.update(
                    "INSERT INTO sensitive_word_import (tenant_id, filename, total, imported, skipped, error_preview, "
                            + "operator) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    tenantId,
                    filename,
                    total,
                    accepted.size(),
                    skipped,
                    errors.isEmpty() ? null : String.join("；", errors),
                    userId == null ? "system" : "user:" + userId);
            store.invalidate(tenantId);
            publish(
                    "SENSITIVE_WORD_IMPORT",
                    tenantId,
                    "imported=" + accepted.size() + ", skipped=" + skipped,
                    operatorOf(userId));
        }
        return new ImportResult(
                total,
                accepted.size(),
                total - accepted.size(),
                errors,
                preview,
                accepted.stream().map(item -> item[0]).limit(20).toList());
    }

    /**
     * 试跑检测：按当前生效词库（平台模板 ∪ 租户词 − 白名单）匹配一段文本。
     *
     * <p>返回的命中词只保留首字其余打码，避免把平台模板词原文披露给租户；
     * 打码后的文本一并返回，便于运营直接确认 MASK 效果。</p>
     */
    public CheckResult check(long tenantId, String text) {
        if (text == null || text.isBlank()) {
            return new CheckResult("PASS", "", 0, 0, 0, List.of());
        }
        List<SensitiveWordEntry> entries = new ArrayList<>(store.effective(tenantId));
        entries.sort(Comparator.comparingInt(
                        (SensitiveWordEntry entry) -> entry.word().length())
                .reversed());
        String sanitized = text;
        List<Hit> hits = new ArrayList<>();
        int blocked = 0;
        int masked = 0;
        int warned = 0;
        for (SensitiveWordEntry entry : entries) {
            if (hits.size() >= MAX_CHECK_HITS) {
                break;
            }
            String word = entry.word();
            if (word == null
                    || word.isEmpty()
                    || !sanitized.toLowerCase(Locale.ROOT).contains(word)) {
                continue;
            }
            String action = entry.action() == null ? "BLOCK" : entry.action();
            if ("MASK".equals(action)) {
                masked++;
                sanitized = Pattern.compile(Pattern.quote(word), Pattern.CASE_INSENSITIVE)
                        .matcher(sanitized)
                        .replaceAll("***");
            } else if ("WARN".equals(action)) {
                warned++;
            } else {
                blocked++;
            }
            hits.add(new Hit(maskWord(word), entry.category(), action));
        }
        String decision = blocked > 0 ? "BLOCK" : masked > 0 ? "MASK" : warned > 0 ? "WARN" : "PASS";
        return new CheckResult(decision, sanitized, blocked, masked, warned, hits);
    }

    /** 只露首字：平台模板词不给原文。 */
    private static String maskWord(String word) {
        if (word.length() <= 1) {
            return "*";
        }
        return word.substring(0, 1) + "*".repeat(Math.min(word.length() - 1, 6));
    }

    /** 模板：只披露类别与条数，不返回具体词条。 */
    public TemplateView template() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String category : CATEGORIES) {
            counts.put(category, 0);
        }
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT category, COUNT(*) AS cnt FROM sensitive_word WHERE tenant_id = 0 AND deleted = 0 "
                        + "GROUP BY category")) {
            counts.put(String.valueOf(row.get("category")), ((Number) row.get("cnt")).intValue());
        }
        int total = counts.values().stream().mapToInt(Integer::intValue).sum();
        List<TemplateVersion> versions = jdbc.query(
                "SELECT code, name, version, word_count, status FROM sensitive_word_template "
                        + "WHERE deleted = 0 ORDER BY id DESC",
                (rs, rowNum) -> new TemplateVersion(
                        rs.getString("code"),
                        rs.getString("name"),
                        rs.getString("version"),
                        rs.getInt("word_count"),
                        rs.getString("status")));
        return new TemplateView(total, counts, versions);
    }

    private List<String[]> parse(List<String> lines) {
        List<String[]> result = new ArrayList<>();
        if (lines == null) {
            return result;
        }
        for (String raw : lines) {
            if (raw == null) {
                continue;
            }
            String line = raw.replace("\uFEFF", "").trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("[,，\\t]");
            String word = parts[0].trim();
            if ("word".equalsIgnoreCase(word)) {
                continue;
            }
            try {
                requireWord(word);
            } catch (BizException ex) {
                continue;
            }
            String category = parts.length > 1 && !parts[1].isBlank()
                    ? requireCategory(parts[1].trim().toUpperCase(Locale.ROOT))
                    : "ILLEGAL";
            String action = parts.length > 2 && !parts[2].isBlank()
                    ? requireAction(parts[2].trim().toUpperCase(Locale.ROOT))
                    : "BLOCK";
            result.add(new String[] {SensitiveWordAdminService.normalize(word), category, action});
        }
        return result;
    }

    private WordView find(long tenantId, Long id, String word) {
        String sql = id != null
                ? "SELECT id, word, category, action, source, enabled, created_at, updated_at FROM sensitive_word "
                        + "WHERE tenant_id = ? AND id = ? AND deleted = 0"
                : "SELECT id, word, category, action, source, enabled, created_at, updated_at FROM sensitive_word "
                        + "WHERE tenant_id = ? AND word = ? AND deleted = 0";
        Object key = id != null ? id : word;
        List<WordView> rows = jdbc.query(
                sql,
                (rs, rowNum) -> new WordView(
                        rs.getLong("id"),
                        rs.getString("word"),
                        rs.getString("category"),
                        rs.getString("action"),
                        rs.getString("source"),
                        rs.getBoolean("enabled"),
                        toInstant(rs.getTimestamp("created_at")),
                        toInstant(rs.getTimestamp("updated_at"))),
                tenantId,
                key);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "敏感词不存在");
        }
        return rows.get(0);
    }

    private Map<String, Object> requireOwned(long tenantId, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, word, category, action, enabled FROM sensitive_word "
                        + "WHERE id = ? AND tenant_id = ? AND deleted = 0",
                id,
                tenantId);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "敏感词不存在");
        }
        return rows.get(0);
    }

    private boolean exists(long tenantId, String word) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sensitive_word WHERE tenant_id = ? AND word_hash = ? AND deleted = 0",
                Integer.class,
                tenantId,
                hash(word));
        return count != null && count > 0;
    }

    private long count(long tenantId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sensitive_word WHERE tenant_id = ? AND deleted = 0", Long.class, tenantId);
        return count == null ? 0 : count;
    }

    private void publish(String action, long tenantId, String detail, String operator) {
        String safeOperator = operator == null || operator.isBlank() ? "system" : operator;
        events.publishEvent(new FaqAuditEvent(tenantId, action, "sensitive-word", detail, safeOperator));
    }

    private static String operatorOf(Long userId) {
        return userId == null ? "system" : "user:" + userId;
    }

    private static String requireWord(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "敏感词不能为空");
        }
        String normalized = normalize(raw);
        if (normalized.length() > MAX_WORD_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID, "敏感词不能超过 " + MAX_WORD_LENGTH + " 字");
        }
        return normalized;
    }

    private static String normalize(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String requireCategory(String category) {
        if (category == null || !CATEGORIES.contains(category)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "类别只能是 " + String.join(" / ", CATEGORIES));
        }
        return category;
    }

    private static String requireAction(String action) {
        if (action == null || !ACTIONS.contains(action)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "动作只能是 " + String.join(" / ", ACTIONS));
        }
        return action;
    }

    private static String hash(String word) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(word.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static boolean toBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value instanceof Number number && number.intValue() != 0;
    }

    /** @param items 当前页词条 */
    public record Page(List<WordView> items, long total, int page, int size) {}

    public record WordView(
            long id,
            String word,
            String category,
            String action,
            String source,
            boolean enabled,
            Instant createdAt,
            Instant updatedAt) {}

    /**
     * @param parsed  解析出的有效行数
     * @param imported 实际导入（预览时为「将导入」）
     * @param skipped  重复/非法/超上限
     * @param sample   前 20 个词，便于预览确认
     */
    public record ImportResult(
            int parsed, int imported, int skipped, List<String> errors, boolean preview, List<String> sample) {}

    /** @param counts 各类别条数，未出现的类别补 0 */
    public record TemplateView(int total, Map<String, Integer> counts, List<TemplateVersion> versions) {}

    public record TemplateVersion(String code, String name, String version, int wordCount, String status) {}

    /**
     * @param builtinTotal   平台内置词条数（tenant_id = 0）
     * @param categoryCounts 平台内置词按类别分布，未出现的类别补 0
     * @param mineTotal      本租户自建词条数
     * @param effectiveTotal 当前对本租户生效的词条数（平台 ∪ 租户 − 白名单 − 停用）
     */
    public record SummaryView(
            int builtinTotal,
            Map<String, Integer> categoryCounts,
            long mineTotal,
            int effectiveTotal,
            List<TemplateVersion> versions) {}

    /**
     * @param decision  BLOCK / MASK / WARN / PASS，按最严动作汇总
     * @param sanitized 经过 MASK 处理后的文本，可直接对照效果
     * @param hits      命中规则，词只露首字
     */
    public record CheckResult(String decision, String sanitized, int blocked, int masked, int warned, List<Hit> hits) {}

    public record Hit(String word, String category, String action) {}
}
