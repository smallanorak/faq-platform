package com.faqplatform.faq.service;

import com.faqplatform.core.event.FaqChangedEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.core.text.TextNormalizer;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.faq.repository.FaqRowMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * FAQ 维护服务：新增、修改、上下线与查询。
 * <p>状态只由 {@code create(publish=true)}、{@link #changeStatus} 决定；{@link #update} 只改内容，
 * 绝不隐式改变发布状态——否则运营改一个错别字就会把线上问答下线。</p>
 * <p>所有写操作发布 {@link FaqChangedEvent}，由召回插件自行刷新索引，业务层不感知插件。</p>
 */
public class FaqService {

    private static final Logger log = LoggerFactory.getLogger(FaqService.class);

    private static final String COLUMNS =
            "id, tenant_id, question, answer, answer_type, category_id, tags, weight, status";

    private static final String SQL_INSERT = "INSERT INTO faq_item "
            + "(tenant_id, question, question_hash, answer, answer_type, category_id, tags, weight, status) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    /** 注意：不含 status，编辑内容不得改变发布状态。 */
    private static final String SQL_UPDATE = "UPDATE faq_item SET question = ?, question_hash = ?, answer = ?, "
            + "answer_type = ?, category_id = ?, tags = ?, weight = ? "
            + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_UPDATE_STATUS = "UPDATE faq_item SET status = ? "
            + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    /** 软删时改写 question_hash，释放唯一索引占用，允许同租户后续复用同一问题。 */
    private static final String SQL_SOFT_DELETE = "UPDATE faq_item "
            + "SET deleted = 1, question_hash = CONCAT(question_hash, '#', id) "
            + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_INSERT_SYNONYM = "INSERT INTO faq_synonym "
            + "(tenant_id, faq_id, synonym, sort_no) VALUES (?, ?, ?, ?)";

    private static final String SQL_DELETE_SYNONYM = "UPDATE faq_synonym SET deleted = 1 "
            + "WHERE tenant_id = ? AND faq_id = ?";

    private static final String SQL_FIND = "SELECT " + COLUMNS
            + " FROM faq_item WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_EXISTS_QUESTION = "SELECT COUNT(1) FROM faq_item "
            + "WHERE tenant_id = ? AND question_hash = ? AND deleted = 0";

    private static final String SQL_EXISTS_QUESTION_OTHER = "SELECT COUNT(1) FROM faq_item "
            + "WHERE tenant_id = ? AND question_hash = ? AND id <> ? AND deleted = 0";

    private static final String SQL_COUNT = "SELECT COUNT(1) FROM faq_item WHERE tenant_id = ? AND deleted = 0";

    private final JdbcTemplate jdbcTemplate;
    private final ApplicationEventPublisher eventPublisher;
    private final TenantGuard tenantGuard;

    public FaqService(JdbcTemplate jdbcTemplate, ApplicationEventPublisher eventPublisher, TenantGuard tenantGuard) {
        this.jdbcTemplate = jdbcTemplate;
        this.eventPublisher = eventPublisher;
        this.tenantGuard = tenantGuard;
    }

    @Transactional
    public Long create(Long tenantId, FaqCommand command, Long operator) {
        TenantGuard.TenantPolicy policy = tenantGuard == null ? null : tenantGuard.requireActive(tenantId);
        if (policy != null && policy.maxFaq() > 0 && countByTenant(tenantId) >= policy.maxFaq()) {
            throw new BizException(ErrorCode.TENANT_QUOTA_EXCEEDED,
                    "FAQ 条数已达租户上限 " + policy.maxFaq());
        }
        String hash = hash(command.question());
        if (existsQuestion(tenantId, hash, null)) {
            throw new BizException(ErrorCode.FAQ_CONFLICT);
        }
        FaqDoc.Status status = command.publish() ? FaqDoc.Status.PUBLISHED : FaqDoc.Status.DRAFT;
        KeyHolder keyHolder = new GeneratedKeyHolder();
        try {
            jdbcTemplate.update(connection -> {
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
                return ps;
            }, keyHolder);
        } catch (DuplicateKeyException ex) {
            // 并发下 pre-check 可能同时通过，唯一索引是最终防线
            throw new BizException(ErrorCode.FAQ_CONFLICT);
        }
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "创建 FAQ 失败：未获取到主键");
        }
        long faqId = key.longValue();
        saveSynonyms(tenantId, faqId, command.synonyms());
        eventPublisher.publishEvent(new FaqChangedEvent(tenantId, faqId,
                command.publish() ? FaqChangedEvent.ChangeType.PUBLISHED : FaqChangedEvent.ChangeType.CREATED));
        return faqId;
    }

    /**
     * 只更新内容，不改变状态。状态变更请走 {@link #changeStatus}。
     */
    @Transactional
    public void update(Long tenantId, Long faqId, FaqCommand command) {
        FaqDoc existing = require(tenantId, faqId);
        String hash = hash(command.question());
        if (existsQuestion(tenantId, hash, faqId)) {
            throw new BizException(ErrorCode.FAQ_CONFLICT, "同租户下已存在相同问题");
        }
        int updated;
        try {
            updated = jdbcTemplate.update(SQL_UPDATE,
                    command.question().trim(), hash, command.answer(), command.answerType().name(),
                    command.categoryId(), String.join(",", command.tags()), command.weight(),
                    tenantId, faqId);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.FAQ_CONFLICT, "同租户下已存在相同问题");
        }
        if (updated == 0) {
            throw new BizException(ErrorCode.FAQ_NOT_FOUND);
        }
        if (command.publish() && existing.status() != FaqDoc.Status.PUBLISHED) {
            log.info("[tenant={}][faq={}] 编辑请求携带 publish=true，已忽略；发布请调用 publish 接口",
                    tenantId, faqId);
        }
        jdbcTemplate.update(SQL_DELETE_SYNONYM, tenantId, faqId);
        saveSynonyms(tenantId, faqId, command.synonyms());
        eventPublisher.publishEvent(new FaqChangedEvent(tenantId, faqId, FaqChangedEvent.ChangeType.UPDATED));
    }

    @Transactional
    public void changeStatus(Long tenantId, Long faqId, FaqDoc.Status target) {
        requireExists(tenantId, faqId);
        int updated = jdbcTemplate.update(SQL_UPDATE_STATUS, target.name(), tenantId, faqId);
        if (updated == 0) {
            throw new BizException(ErrorCode.FAQ_NOT_FOUND);
        }
        FaqChangedEvent.ChangeType type = target == FaqDoc.Status.PUBLISHED
                ? FaqChangedEvent.ChangeType.PUBLISHED
                : FaqChangedEvent.ChangeType.OFFLINE;
        eventPublisher.publishEvent(new FaqChangedEvent(tenantId, faqId, type));
    }

    @Transactional
    public void delete(Long tenantId, Long faqId) {
        int updated = jdbcTemplate.update(SQL_SOFT_DELETE, tenantId, faqId);
        if (updated == 0) {
            throw new BizException(ErrorCode.FAQ_NOT_FOUND);
        }
        eventPublisher.publishEvent(new FaqChangedEvent(tenantId, faqId, FaqChangedEvent.ChangeType.DELETED));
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
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ? AND deleted = 0");
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        if (status != null && !status.isBlank()) {
            where.append(" AND status = ?");
            params.add(status.trim().toUpperCase(Locale.ROOT));
        }
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(1) FROM faq_item" + where, Long.class, params.toArray());
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add((safePage - 1) * safeSize);
        List<FaqDoc> records = jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM faq_item" + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                FaqRowMapper.INSTANCE, pageParams.toArray());
        return PageResult.of(total == null ? 0 : total, safePage, safeSize, records);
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
            batch.add(new Object[]{tenantId, faqId, synonym.trim(), sortNo++});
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

    private void requireExists(Long tenantId, Long faqId) {
        Long exists = jdbcTemplate.queryForObject(
                "SELECT COUNT(1) FROM faq_item WHERE tenant_id = ? AND id = ? AND deleted = 0",
                Long.class, tenantId, faqId);
        if (exists == null || exists == 0) {
            throw new BizException(ErrorCode.FAQ_NOT_FOUND);
        }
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
}
