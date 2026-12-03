package com.faqplatform.faq.service;

import com.faqplatform.core.event.FaqChangedEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.web.PageResult;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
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
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * FAQ 维护服务：新增、修改、上下线与查询。
 * <p>所有写操作发布 {@link FaqChangedEvent}，由召回插件自行刷新索引，业务层不感知插件。</p>
 */
public class FaqService {

    private static final String COLUMNS =
            "id, tenant_id, question, answer, answer_type, category_id, tags, weight, status";

    private static final String SQL_INSERT = "INSERT INTO faq_item "
            + "(tenant_id, question, question_hash, answer, answer_type, category_id, tags, weight, status) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SQL_UPDATE = "UPDATE faq_item SET question = ?, question_hash = ?, answer = ?, "
            + "answer_type = ?, category_id = ?, tags = ?, weight = ?, status = ? "
            + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_UPDATE_STATUS = "UPDATE faq_item SET status = ? "
            + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_SOFT_DELETE = "UPDATE faq_item SET deleted = 1 "
            + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_INSERT_SYNONYM = "INSERT INTO faq_synonym "
            + "(tenant_id, faq_id, synonym, sort_no) VALUES (?, ?, ?, ?)";

    private static final String SQL_DELETE_SYNONYM = "UPDATE faq_synonym SET deleted = 1 "
            + "WHERE tenant_id = ? AND faq_id = ?";

    private static final String SQL_FIND = "SELECT " + COLUMNS
            + " FROM faq_item WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_EXISTS_QUESTION = "SELECT COUNT(1) FROM faq_item "
            + "WHERE tenant_id = ? AND question_hash = ? AND deleted = 0";

    private final JdbcTemplate jdbcTemplate;
    private final ApplicationEventPublisher eventPublisher;

    public FaqService(JdbcTemplate jdbcTemplate, ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public Long create(Long tenantId, FaqCommand command, Long operator) {
        String hash = hash(command.question());
        Long exists = jdbcTemplate.queryForObject(SQL_EXISTS_QUESTION, Long.class, tenantId, hash);
        if (exists != null && exists > 0) {
            throw new BizException(ErrorCode.FAQ_CONFLICT);
        }
        FaqDoc.Status status = command.publish() ? FaqDoc.Status.PUBLISHED : FaqDoc.Status.DRAFT;
        KeyHolder keyHolder = new GeneratedKeyHolder();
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

    @Transactional
    public void update(Long tenantId, Long faqId, FaqCommand command) {
        requireExists(tenantId, faqId);
        String hash = hash(command.question());
        FaqDoc.Status status = command.publish() ? FaqDoc.Status.PUBLISHED : FaqDoc.Status.DRAFT;
        int updated = jdbcTemplate.update(SQL_UPDATE,
                command.question().trim(), hash, command.answer(), command.answerType().name(),
                command.categoryId(), String.join(",", command.tags()), command.weight(),
                status.name(), tenantId, faqId);
        if (updated == 0) {
            throw new BizException(ErrorCode.FAQ_NOT_FOUND);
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
        List<FaqDoc> docs = jdbcTemplate.query(SQL_FIND, ROW_MAPPER, tenantId, faqId);
        return docs.isEmpty() ? Optional.empty() : Optional.of(docs.get(0));
    }

    public FaqDoc require(Long tenantId, Long faqId) {
        return find(tenantId, faqId).orElseThrow(() -> new BizException(ErrorCode.FAQ_NOT_FOUND));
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
                ROW_MAPPER, pageParams.toArray());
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

    private void requireExists(Long tenantId, Long faqId) {
        if (find(tenantId, faqId).isEmpty()) {
            throw new BizException(ErrorCode.FAQ_NOT_FOUND);
        }
    }

    /** 问题归一化后取 SHA-256，用于同租户去重。 */
    static String hash(String question) {
        String normalized = question == null ? "" : question.trim().toLowerCase(Locale.ROOT);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    private static final RowMapper<FaqDoc> ROW_MAPPER = (rs, rowNum) -> {
        long rawCategoryId = rs.getLong("category_id");
        Long categoryId = rs.wasNull() ? null : rawCategoryId;
        String tags = rs.getString("tags");
        return new FaqDoc(
                rs.getLong("id"),
                rs.getLong("tenant_id"),
                rs.getString("question"),
                rs.getString("answer"),
                FaqDoc.AnswerType.valueOf(rs.getString("answer_type")),
                categoryId,
                tags == null || tags.isBlank() ? List.<String>of() : Arrays.stream(tags.split(","))
                        .map(String::trim)
                        .filter(tag -> !tag.isEmpty())
                        .toList(),
                List.of(),
                rs.getInt("weight"),
                FaqDoc.Status.valueOf(rs.getString("status")));
    };
}
