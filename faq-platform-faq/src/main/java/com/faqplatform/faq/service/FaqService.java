package com.faqplatform.faq.service;

import com.faqplatform.core.audit.AuditAction;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.event.FaqChangedEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.core.text.TextNormalizer;
import com.faqplatform.core.web.EnumParams;
import com.faqplatform.core.web.Limits;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.faq.repository.FaqRowMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;

/**
 * FAQ 维护服务：新增、修改、状态流转、版本快照、回滚与查询。
 * <p>状态只由 {@code create(publish=true)} 与 {@link #transition} 决定；{@link #update} 只改内容，
 * 不改变发布状态，否则运营改一个错别字就会把线上问答下线。</p>
 * <p>所有写操作发布 {@link FaqChangedEvent}（供召回插件刷新索引）与 {@link FaqAuditEvent}（供审计落库），
 * 业务层不感知下游实现。</p>
 */
public class FaqService {

    private static final Logger log = LoggerFactory.getLogger(FaqService.class);

    private static final String COLUMNS =
            "id, tenant_id, question, answer, answer_type, category_id, tags, weight, status";

    private static final String SQL_INSERT = "INSERT INTO faq_item "
            + "(tenant_id, question, question_hash, answer, answer_type, category_id, tags, weight, status, "
            + "published_by, published_at) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    /** 注意：不含 status，编辑内容不得改变发布状态。 */
    private static final String SQL_UPDATE = "UPDATE faq_item SET question = ?, question_hash = ?, answer = ?, "
            + "answer_type = ?, category_id = ?, tags = ?, weight = ? "
            + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_UPDATE_STATUS =
            "UPDATE faq_item SET status = ? " + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    /** 提交审核顺带记下操作人；驳回回草稿不改提交人，保留「谁提交过」。 */
    private static final String SQL_SUBMIT_STATUS = "UPDATE faq_item SET status = ?, "
            + "submitted_by = ?, submitted_at = CURRENT_TIMESTAMP(3) "
            + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_PUBLISH_STATUS = "UPDATE faq_item SET status = ?, "
            + "published_by = ?, published_at = CURRENT_TIMESTAMP(3) "
            + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_STATUS_ACTORS = "SELECT submitted_by, submitted_at, published_by, published_at "
            + "FROM faq_item WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_UPDATE_PUBLISHED = "UPDATE faq_item SET question = ?, question_hash = ?, "
            + "answer = ?, answer_type = ?, category_id = ?, tags = ?, weight = ?, status = 'PUBLISHED', "
            + "published_by = ?, published_at = CURRENT_TIMESTAMP(3) "
            + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    /** 软删时改写 question_hash，释放唯一索引占用，允许同租户后续复用同一问题。 */
    private static final String SQL_SOFT_DELETE = "UPDATE faq_item "
            + "SET deleted = 1, question_hash = CONCAT(question_hash, '#', id) "
            + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_INSERT_SYNONYM =
            "INSERT INTO faq_synonym " + "(tenant_id, faq_id, synonym, sort_no) VALUES (?, ?, ?, ?)";

    private static final String SQL_DELETE_SYNONYM =
            "UPDATE faq_synonym SET deleted = 1 " + "WHERE tenant_id = ? AND faq_id = ?";

    private static final String SQL_FIND =
            "SELECT " + COLUMNS + " FROM faq_item WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_SYNONYMS = "SELECT synonym FROM faq_synonym "
            + "WHERE tenant_id = ? AND faq_id = ? AND deleted = 0 ORDER BY sort_no, id";

    private static final String SQL_MAX_SYNONYM_SORT =
            "SELECT COALESCE(MAX(sort_no), -1) FROM faq_synonym " + "WHERE tenant_id = ? AND faq_id = ?";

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

    /** 单条 FAQ 的同义问法上限。超过这个数说明该问题本身该拆成多条，而不是继续堆别名。 */
    private static final int MAX_SYNONYMS_PER_FAQ = 20;

    /** 按 id 反查缺口时的 in 列表上限：候选来自一次未命中扫描，正常远小于这个数。 */
    private static final int MAX_GAP_LOOKUP = 500;

    /** 按 id 反查缺口：占位符数量由调用方按 id 个数拼出来，id 本身走预编译参数。 */
    private static final String SQL_SYNONYM_GAPS_BY_IDS = "SELECT f.id, f.question, COUNT(s.id) AS synonym_count "
            + "FROM faq_item f LEFT JOIN faq_synonym s "
            + "ON s.tenant_id = f.tenant_id AND s.faq_id = f.id AND s.deleted = 0 "
            + "WHERE f.tenant_id = ? AND f.status = 'PUBLISHED' AND f.deleted = 0 AND f.id IN (%s) "
            + "GROUP BY f.id, f.question HAVING COUNT(s.id) < ?";

    /** 单条同义问法长度上限，与 {@code faq_synonym.synonym VARCHAR(500)} 留出余量。 */
    private static final int MAX_SYNONYM_LENGTH = 200;

    private static final String SQL_EXISTS_QUESTION =
            "SELECT COUNT(1) FROM faq_item " + "WHERE tenant_id = ? AND question_hash = ? AND deleted = 0";

    private static final String SQL_EXISTS_QUESTION_OTHER =
            "SELECT COUNT(1) FROM faq_item " + "WHERE tenant_id = ? AND question_hash = ? AND id <> ? AND deleted = 0";

    private static final String SQL_COUNT = "SELECT COUNT(1) FROM faq_item WHERE tenant_id = ? AND deleted = 0";

    private static final String SQL_ALL_TAGS =
            "SELECT tags FROM faq_item " + "WHERE tenant_id = ? AND deleted = 0 AND tags IS NOT NULL AND tags <> ''";

    private static final String SQL_UPDATE_TAGS =
            "UPDATE faq_item SET tags = ? " + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    /** 单标签长度上限：留足余量给 {@code tags VARCHAR(500)} 里其它标签。 */
    private static final int MAX_TAG_LENGTH = 50;

    /** 单条 FAQ 最多标签数。 */
    private static final int MAX_TAGS_PER_FAQ = 20;

    private final JdbcTemplate jdbcTemplate;
    private final ApplicationEventPublisher eventPublisher;
    private final TenantGuard tenantGuard;
    private final FaqVersionService versionService;
    private final FaqCategoryService categoryService;
    private final ObjectMapper objectMapper;

    public FaqService(
            JdbcTemplate jdbcTemplate,
            ApplicationEventPublisher eventPublisher,
            TenantGuard tenantGuard,
            FaqVersionService versionService,
            FaqCategoryService categoryService,
            ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.eventPublisher = eventPublisher;
        this.tenantGuard = tenantGuard;
        this.versionService = versionService;
        this.categoryService = categoryService;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public Long create(Long tenantId, FaqCommand command, String operator) {
        TenantGuard.TenantPolicy policy = tenantGuard == null ? null : tenantGuard.requireActive(tenantId);
        if (policy != null && policy.maxFaq() > 0 && countByTenant(tenantId) >= policy.maxFaq()) {
            throw new BizException(ErrorCode.TENANT_QUOTA_EXCEEDED, "FAQ 条数已达租户上限 " + policy.maxFaq());
        }
        checkCategory(tenantId, command.categoryId());
        String hash = hash(command.question());
        if (existsQuestion(tenantId, hash, null)) {
            throw new BizException(ErrorCode.FAQ_CONFLICT);
        }
        FaqDoc.Status status = command.publish() ? FaqDoc.Status.PUBLISHED : FaqDoc.Status.DRAFT;
        Long faqId = insert(command, tenantId, hash, status, operator);
        saveSynonyms(tenantId, faqId, command.synonyms());
        if (command.publish()) {
            FaqDoc created = withSynonyms(tenantId, find(tenantId, faqId).orElseThrow());
            snapshot(tenantId, created, operator);
        }
        eventPublisher.publishEvent(new FaqChangedEvent(
                tenantId,
                faqId,
                command.publish() ? FaqChangedEvent.ChangeType.PUBLISHED : FaqChangedEvent.ChangeType.CREATED));
        audit(
                tenantId,
                command.publish() ? AuditAction.FAQ_CREATE_PUBLISHED : AuditAction.FAQ_CREATE,
                faqId,
                detailOfQuestion(command.question()),
                operator);
        return faqId;
    }

    /**
     * 只更新内容，不改变状态。状态变更请走 {@link #transition}。
     */
    @Transactional
    public void update(Long tenantId, Long faqId, FaqCommand command, String operator) {
        FaqDoc existing = require(tenantId, faqId);
        checkCategory(tenantId, command.categoryId());
        String hash = hash(command.question());
        if (existsQuestion(tenantId, hash, faqId)) {
            throw new BizException(ErrorCode.FAQ_CONFLICT, "同租户下已存在相同问题");
        }
        int updated;
        try {
            updated = jdbcTemplate.update(
                    SQL_UPDATE,
                    command.question().trim(),
                    hash,
                    command.answer(),
                    command.answerType().name(),
                    command.categoryId(),
                    String.join(",", command.tags()),
                    command.weight(),
                    tenantId,
                    faqId);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.FAQ_CONFLICT, "同租户下已存在相同问题");
        }
        if (updated == 0) {
            throw new BizException(ErrorCode.FAQ_NOT_FOUND);
        }
        if (command.publish() && existing.status() != FaqDoc.Status.PUBLISHED) {
            log.info("[tenant={}][faq={}] 编辑请求携带 publish=true，已忽略；发布请调用状态接口", tenantId, faqId);
        }
        jdbcTemplate.update(SQL_DELETE_SYNONYM, tenantId, faqId);
        saveSynonyms(tenantId, faqId, command.synonyms());
        eventPublisher.publishEvent(new FaqChangedEvent(tenantId, faqId, FaqChangedEvent.ChangeType.UPDATED));
        audit(tenantId, AuditAction.FAQ_UPDATE, faqId, detailOfQuestion(command.question()), operator);
    }

    /**
     * 状态流转，非法流转由状态机拒绝。
     *
     * @param target 目标状态
     */
    @Transactional
    public void transition(Long tenantId, Long faqId, FaqDoc.Status target, String operator) {
        FaqDoc doc = require(tenantId, faqId);
        if (doc.status() == target) {
            // 幂等：重复提交/重复点击同一个动作视为成功，不写版本、不发事件、不重复审计
            return;
        }
        FaqStatusMachine.check(doc.status(), target);
        int updated =
                switch (target) {
                    case PENDING -> jdbcTemplate.update(
                            SQL_SUBMIT_STATUS, target.name(), operatorOf(operator), tenantId, faqId);
                    case PUBLISHED -> jdbcTemplate.update(
                            SQL_PUBLISH_STATUS, target.name(), operatorOf(operator), tenantId, faqId);
                    default -> jdbcTemplate.update(SQL_UPDATE_STATUS, target.name(), tenantId, faqId);
                };
        if (updated == 0) {
            throw new BizException(ErrorCode.FAQ_NOT_FOUND);
        }
        if (target == FaqDoc.Status.PUBLISHED) {
            // 快照记录的是「发布后」的样子，否则历史版本里状态会停留在流转前
            snapshot(tenantId, withSynonyms(tenantId, doc).withStatus(target), operator);
        }
        FaqChangedEvent.ChangeType type = target == FaqDoc.Status.PUBLISHED
                ? FaqChangedEvent.ChangeType.PUBLISHED
                : FaqChangedEvent.ChangeType.OFFLINE;
        eventPublisher.publishEvent(new FaqChangedEvent(tenantId, faqId, type));
        audit(tenantId, actionOf(target), faqId, detailOfQuestion(doc.question()), operator);
    }

    /**
     * 回滚到指定版本：内容整体恢复并置为已发布，同时记录一个新版本。
     */
    @Transactional
    public void rollback(Long tenantId, Long faqId, int version, String operator) {
        FaqDoc current = require(tenantId, faqId);
        FaqDoc target = readSnapshot(tenantId, faqId, version);
        checkCategory(tenantId, target.categoryId());
        String hash = hash(target.question());
        if (existsQuestion(tenantId, hash, faqId)) {
            throw new BizException(ErrorCode.FAQ_CONFLICT, "回滚后的标准问题与现有条目重复");
        }
        int updated;
        try {
            updated = jdbcTemplate.update(
                    SQL_UPDATE_PUBLISHED,
                    target.question().trim(),
                    hash,
                    target.answer(),
                    target.answerType().name(),
                    target.categoryId(),
                    String.join(",", target.tags()),
                    target.weight(),
                    operatorOf(operator),
                    tenantId,
                    faqId);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.FAQ_CONFLICT, "回滚后的标准问题与现有条目重复");
        }
        if (updated == 0) {
            throw new BizException(ErrorCode.FAQ_NOT_FOUND);
        }
        jdbcTemplate.update(SQL_DELETE_SYNONYM, tenantId, faqId);
        saveSynonyms(tenantId, faqId, target.synonyms());
        FaqDoc restored = withSynonyms(tenantId, require(tenantId, faqId));
        snapshot(tenantId, restored, operator);
        eventPublisher.publishEvent(new FaqChangedEvent(tenantId, faqId, FaqChangedEvent.ChangeType.PUBLISHED));
        audit(tenantId, AuditAction.FAQ_ROLLBACK, faqId, "from=" + current.status() + ",version=" + version, operator);
    }

    public List<FaqVersionService.VersionView> versions(Long tenantId, Long faqId, int limit) {
        require(tenantId, faqId);
        return versionService.list(tenantId, faqId, limit);
    }

    public FaqVersionService.VersionView version(Long tenantId, Long faqId, int version) {
        require(tenantId, faqId);
        return versionService
                .find(tenantId, faqId, version)
                .orElseThrow(() -> new BizException(ErrorCode.FAQ_NOT_FOUND, "版本不存在：" + version));
    }

    /** 字段级差异：仅比较内容字段，状态与版本不参与。 */
    public List<FieldDiff> diff(Long tenantId, Long faqId, int fromVersion, int toVersion) {
        FaqDoc from = readSnapshot(tenantId, faqId, fromVersion);
        FaqDoc to = readSnapshot(tenantId, faqId, toVersion);
        List<FieldDiff> diffs = new ArrayList<>();
        addDiff(diffs, "question", from.question(), to.question());
        addDiff(diffs, "answer", from.answer(), to.answer());
        addDiff(diffs, "answerType", String.valueOf(from.answerType()), String.valueOf(to.answerType()));
        addDiff(diffs, "categoryId", String.valueOf(from.categoryId()), String.valueOf(to.categoryId()));
        addDiff(diffs, "tags", String.join(",", from.tags()), String.join(",", to.tags()));
        addDiff(diffs, "synonyms", String.join(",", from.synonyms()), String.join(",", to.synonyms()));
        addDiff(diffs, "weight", String.valueOf(from.weight()), String.valueOf(to.weight()));
        return diffs;
    }

    @Transactional
    public void delete(Long tenantId, Long faqId, String operator) {
        FaqDoc doc = find(tenantId, faqId).orElse(null);
        int updated = jdbcTemplate.update(SQL_SOFT_DELETE, tenantId, faqId);
        if (updated == 0) {
            throw new BizException(ErrorCode.FAQ_NOT_FOUND);
        }
        eventPublisher.publishEvent(new FaqChangedEvent(tenantId, faqId, FaqChangedEvent.ChangeType.DELETED));
        audit(tenantId, AuditAction.FAQ_DELETE, faqId, doc == null ? null : detailOfQuestion(doc.question()), operator);
    }

    public Optional<FaqDoc> find(Long tenantId, Long faqId) {
        List<FaqDoc> docs = jdbcTemplate.query(SQL_FIND, FaqRowMapper.INSTANCE, tenantId, faqId);
        return docs.isEmpty() ? Optional.empty() : Optional.of(docs.get(0));
    }

    public FaqDoc require(Long tenantId, Long faqId) {
        return find(tenantId, faqId).orElseThrow(() -> new BizException(ErrorCode.FAQ_NOT_FOUND));
    }

    /**
     * 「谁提交、谁发布」——只回最近一次，历史流转在 {@code faq_version} 与 {@code audit_log}。
     * <p>四态机不限制「提交人 = 审核人」：当前无账号体系，同一个人可以把 DRAFT 推到 PUBLISHED。
     * 该接口回答「是不是同一人」，不负责拦截。</p>
     */
    public StatusActors statusActors(Long tenantId, Long faqId) {
        return jdbcTemplate.query(
                SQL_STATUS_ACTORS,
                rs -> {
                    if (!rs.next()) {
                        throw new BizException(ErrorCode.FAQ_NOT_FOUND);
                    }
                    Timestamp submittedAt = rs.getTimestamp("submitted_at");
                    Timestamp publishedAt = rs.getTimestamp("published_at");
                    return new StatusActors(
                            rs.getString("submitted_by"),
                            submittedAt == null ? null : submittedAt.toInstant(),
                            rs.getString("published_by"),
                            publishedAt == null ? null : publishedAt.toInstant());
                },
                tenantId,
                faqId);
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

    /** LIKE 模式转义：先把转义符自身翻倍，再转 {@code %} 与 {@code _}。 */
    private static String escapeLike(String raw) {
        return raw.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    /** 供导入服务使用：按问题指纹查找已有条目。 */
    public Optional<Long> findIdByQuestion(Long tenantId, String question) {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM faq_item WHERE tenant_id = ? AND question_hash = ? AND deleted = 0",
                Long.class,
                tenantId,
                hash(question));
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
                hashToQuestion.put(hash(question), question);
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
    public List<TagCount> tags(Long tenantId) {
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
                .map(entry -> new TagCount(entry.getKey(), entry.getValue()))
                .toList();
    }

    /**
     * 只改标签，不动内容与状态。
     *
     * <p>批量打标签由 {@code FaqBatchService} 逐条调用本方法，保证每条都有自己的审计记录与索引刷新事件，
     * 而不是一条 SQL 改一批、事后补一条笼统审计。</p>
     */
    @Transactional
    public void updateTags(Long tenantId, Long faqId, List<String> tags, String operator) {
        FaqDoc doc = require(tenantId, faqId);
        String joined = String.join(",", normalizeTags(tags));
        jdbcTemplate.update(SQL_UPDATE_TAGS, joined, tenantId, faqId);
        eventPublisher.publishEvent(new FaqChangedEvent(tenantId, faqId, FaqChangedEvent.ChangeType.UPDATED));
        audit(tenantId, AuditAction.FAQ_TAG_UPDATE, faqId, "tags=" + abbreviate(joined), operator);
    }

    /** 标签清洗：去空白、去空串、去重保序，并限制个数与单标签长度，避免撑爆 {@code tags VARCHAR(500)}。 */
    public static List<String> normalizeTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return List.of();
        }
        java.util.LinkedHashSet<String> unique = new java.util.LinkedHashSet<>();
        for (String tag : tags) {
            if (tag == null) {
                continue;
            }
            String trimmed = tag.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.length() > MAX_TAG_LENGTH) {
                throw new BizException(ErrorCode.PARAM_INVALID, "单个标签长度不能超过 " + MAX_TAG_LENGTH);
            }
            if (trimmed.contains(",")) {
                throw new BizException(ErrorCode.PARAM_INVALID, "标签不能包含英文逗号");
            }
            unique.add(trimmed);
        }
        if (unique.size() > MAX_TAGS_PER_FAQ) {
            throw new BizException(ErrorCode.PARAM_INVALID, "单个 FAQ 最多 " + MAX_TAGS_PER_FAQ + " 个标签");
        }
        return List.copyOf(unique);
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

    private Long insert(FaqCommand command, Long tenantId, String hash, FaqDoc.Status status, String operator) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        boolean published = status == FaqDoc.Status.PUBLISHED;
        try {
            jdbcTemplate.update(
                    connection -> {
                        PreparedStatement ps = connection.prepareStatement(SQL_INSERT, Statement.RETURN_GENERATED_KEYS);
                        ps.setLong(1, tenantId);
                        ps.setString(2, command.question().trim());
                        ps.setString(3, hash);
                        ps.setString(4, command.answer());
                        ps.setString(5, command.answerType().name());
                        if (command.categoryId() == null) {
                            ps.setNull(6, Types.BIGINT);
                        } else {
                            ps.setLong(6, command.categoryId());
                        }
                        ps.setString(7, String.join(",", command.tags()));
                        ps.setInt(8, command.weight());
                        ps.setString(9, status.name());
                        // 建即发布：直接记下发布人和时间，否则详情里会出现「已发布但没人发布过」
                        if (published) {
                            ps.setString(10, operatorOf(operator));
                            ps.setTimestamp(11, new Timestamp(System.currentTimeMillis()));
                        } else {
                            ps.setNull(10, Types.VARCHAR);
                            ps.setNull(11, Types.TIMESTAMP);
                        }
                        return ps;
                    },
                    keyHolder);
        } catch (DuplicateKeyException ex) {
            // 并发下 pre-check 可能同时通过，唯一索引是最终防线
            throw new BizException(ErrorCode.FAQ_CONFLICT);
        }
        Number key = extractKey(keyHolder);
        if (key == null) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "创建 FAQ 失败：未获取到主键");
        }
        return key.longValue();
    }

    /**
     * 兼容两种驱动行为：MySQL 返回单键（getKey 可用），H2 可能把带默认值的列一并返回。
     */
    private Number extractKey(KeyHolder keyHolder) {
        try {
            return keyHolder.getKey();
        } catch (org.springframework.dao.InvalidDataAccessApiUsageException ex) {
            java.util.Map<String, Object> keys = keyHolder.getKeys();
            if (keys == null) {
                return null;
            }
            Object id = keys.get("ID");
            if (id instanceof Number number) {
                return number;
            }
            return keys.values().stream()
                    .filter(Number.class::isInstance)
                    .map(Number.class::cast)
                    .findFirst()
                    .orElse(null);
        }
    }

    private void snapshot(Long tenantId, FaqDoc doc, String operator) {
        if (versionService == null || objectMapper == null) {
            return;
        }
        try {
            versionService.snapshot(tenantId, doc.id(), objectMapper.writeValueAsString(doc), operator);
        } catch (JsonProcessingException ex) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "版本快照序列化失败");
        }
    }

    private FaqDoc readSnapshot(Long tenantId, Long faqId, int version) {
        FaqVersionService.VersionView view = versionService
                .find(tenantId, faqId, version)
                .orElseThrow(() -> new BizException(ErrorCode.FAQ_NOT_FOUND, "版本不存在：" + version));
        try {
            return objectMapper.readValue(view.snapshot(), FaqDoc.class);
        } catch (JsonProcessingException ex) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "版本快照解析失败");
        }
    }

    private void checkCategory(Long tenantId, Long categoryId) {
        if (categoryService != null) {
            categoryService.checkCategory(tenantId, categoryId);
        }
    }

    private FaqDoc withSynonyms(Long tenantId, FaqDoc doc) {
        return doc.withSynonyms(synonymsOf(tenantId, doc.id()));
    }

    private void addDiff(List<FieldDiff> diffs, String field, String from, String to) {
        if (!Objects.equals(from, to)) {
            diffs.add(new FieldDiff(field, from, to));
        }
    }

    private AuditAction actionOf(FaqDoc.Status target) {
        return switch (target) {
            case PENDING -> AuditAction.FAQ_SUBMIT;
            case PUBLISHED -> AuditAction.FAQ_PUBLISH;
            case OFFLINE -> AuditAction.FAQ_OFFLINE;
            case DRAFT -> AuditAction.FAQ_REJECT;
        };
    }

    private void audit(Long tenantId, AuditAction action, Long faqId, String detail, String operator) {
        eventPublisher.publishEvent(
                new FaqAuditEvent(tenantId, action.name(), "faq:" + faqId, detail, operatorOf(operator)));
    }

    /** operator 允许为空（内部调用、脚本导入），落库与审计统一记成 admin，避免出现 NULL 与空串两种"没人"。 */
    private String operatorOf(String operator) {
        return operator == null || operator.isBlank() ? "admin" : operator;
    }

    /** 审计详情统一格式：只记录问题摘要，避免把整段答案写进日志。 */
    private String detailOfQuestion(String question) {
        return question == null ? null : "question=" + abbreviate(question);
    }

    private String abbreviate(String text) {
        return text.length() <= 120 ? text : text.substring(0, 120) + "...";
    }

    private void saveSynonyms(Long tenantId, Long faqId, List<String> synonyms) {
        if (synonyms == null || synonyms.isEmpty()) {
            return;
        }
        List<Object[]> batch = new ArrayList<>(synonyms.size());
        int sortNo = 0;
        for (String synonym : synonyms) {
            if (synonym == null || synonym.isBlank()) {
                continue;
            }
            batch.add(new Object[] {tenantId, faqId, synonym.trim(), sortNo++});
        }
        if (!batch.isEmpty()) {
            jdbcTemplate.batchUpdate(SQL_INSERT_SYNONYM, batch);
        }
    }

    private boolean existsQuestion(Long tenantId, String hash, Long excludeId) {
        Long exists = excludeId == null
                ? jdbcTemplate.queryForObject(SQL_EXISTS_QUESTION, Long.class, tenantId, hash)
                : jdbcTemplate.queryForObject(SQL_EXISTS_QUESTION_OTHER, Long.class, tenantId, hash, excludeId);
        return exists != null && exists > 0;
    }

    /**
     * 问题归一化后取 SHA-256，用于同租户去重。
     * <p>归一化与检索共用 {@link TextNormalizer}，避免全角/空白差异绕过重复校验。</p>
     */
    static String hash(String question) {
        String normalized = TextNormalizer.normalize(question);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    /**
     * 追加同义问法，不覆盖已有条目。
     *
     * <p>与 {@link #update} 的区别：编辑接口整组替换同义问法，前端少传一条就等于删掉一条；
     * 补全场景只往上加，已有说法一律保留。</p>
     *
     * <p>去重按 {@link TextNormalizer#normalize} 归一化后比较，因此「怎么重置密码？」与
     * 「如何重置密码」不会被当成两条；与该 FAQ 的标准问题重复的也会跳过。</p>
     *
     * @return 实际新增的条数（被去重或超出上限的条目不计）
     */
    @Transactional
    public int appendSynonyms(Long tenantId, Long faqId, List<String> synonyms, String operator) {
        FaqDoc doc = require(tenantId, faqId);
        if (synonyms == null || synonyms.isEmpty()) {
            return 0;
        }
        List<String> existing = synonymsOf(tenantId, faqId);
        Set<String> seen = new HashSet<>();
        for (String synonym : existing) {
            seen.add(TextNormalizer.normalize(synonym));
        }
        seen.add(TextNormalizer.normalize(doc.question()));

        int room = MAX_SYNONYMS_PER_FAQ - existing.size();
        if (room <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "同义问法已达上限 " + MAX_SYNONYMS_PER_FAQ + " 条");
        }
        Integer maxSort = jdbcTemplate.queryForObject(SQL_MAX_SYNONYM_SORT, Integer.class, tenantId, faqId);
        int sortNo = (maxSort == null ? -1 : maxSort) + 1;
        List<Object[]> batch = new ArrayList<>();
        for (String raw : synonyms) {
            if (batch.size() >= room) {
                break;
            }
            String text = raw == null ? "" : raw.trim();
            if (text.isEmpty() || text.length() > MAX_SYNONYM_LENGTH) {
                continue;
            }
            String key = TextNormalizer.normalize(text);
            if (key.isEmpty() || !seen.add(key)) {
                continue;
            }
            batch.add(new Object[] {tenantId, faqId, text, sortNo++});
        }
        if (batch.isEmpty()) {
            return 0;
        }
        jdbcTemplate.batchUpdate(SQL_INSERT_SYNONYM, batch);
        eventPublisher.publishEvent(new FaqChangedEvent(tenantId, faqId, FaqChangedEvent.ChangeType.UPDATED));
        audit(
                tenantId,
                AuditAction.FAQ_UPDATE,
                faqId,
                detailOfQuestion(doc.question()) + " synonyms+=" + batch.size(),
                operator);
        return batch.size();
    }

    /**
     * 已发布且同义问法少于 {@code maxSynonyms} 条的 FAQ，按缺口从小到大返回。
     * 只取已发布的：草稿和待审条目还没进索引，补了也不影响线上召回。
     */
    public List<SynonymGap> synonymGaps(Long tenantId, int maxSynonyms, int limit) {
        if (maxSynonyms <= 0 || limit <= 0) {
            return List.of();
        }
        return jdbcTemplate.query(
                SQL_SYNONYM_GAPS,
                (rs, rowNum) -> new SynonymGap(rs.getLong("id"), rs.getString("question"), rs.getInt("synonym_count")),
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
    public Map<Long, SynonymGap> synonymGapsByIds(Long tenantId, Collection<Long> faqIds, int maxSynonyms) {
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
        Map<Long, SynonymGap> result = new HashMap<>(ids.size() * 2);
        jdbcTemplate.query(
                sql,
                rs -> {
                    SynonymGap gap =
                            new SynonymGap(rs.getLong("id"), rs.getString("question"), rs.getInt("synonym_count"));
                    result.put(gap.faqId(), gap);
                },
                args.toArray());
        return result;
    }

    /**
     * @param faqId         FAQ 主键
     * @param question      标准问题
     * @param synonymCount  当前同义问法条数
     */
    public record SynonymGap(Long faqId, String question, int synonymCount) {}

    /**
     * @param submittedBy 最近一次提交审核的人（管理令牌 name）
     * @param submittedAt 提交时间
     * @param publishedBy 最近一次发布的人
     * @param publishedAt 发布时间
     */
    public record StatusActors(String submittedBy, Instant submittedAt, String publishedBy, Instant publishedAt) {}

    /**
     * @param field 字段名
     * @param from  旧值
     * @param to    新值
     */
    public record FieldDiff(String field, String from, String to) {}

    /**
     * 标签云条目。
     *
     * @param tag   标签文本
     * @param count 本租户使用该标签的 FAQ 条数
     */
    public record TagCount(String tag, int count) {}
}
