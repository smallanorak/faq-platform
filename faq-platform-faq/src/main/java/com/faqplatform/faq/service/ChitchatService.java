package com.faqplatform.faq.service;

import com.faqplatform.core.audit.AuditAction;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.spi.ChitchatPlugin;
import com.faqplatform.core.text.TextNormalizer;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

/**
 * 闲聊问答：独立于专业 FAQ 的低优先级寒暄库。
 *
 * <p>匹配只做归一化后的精确 + 包含，刻意不做复杂打分——闲聊量小、诉求简单，
 * 命中即返回、未命中回落兜底。参与 Pipeline 的入口是 {@link #match}。</p>
 */
public class ChitchatService implements ChitchatPlugin {

    private static final int MAX_QUESTION = 200;
    private static final int MAX_ANSWER = 1000;

    private static final String SQL_LIST = "SELECT id, question, answer, sort_no, enabled, created_at, updated_at "
            + "FROM faq_chitchat WHERE tenant_id = ? AND deleted = 0 ORDER BY sort_no, id";

    private static final String SQL_FIND = "SELECT id, question, answer, sort_no, enabled, created_at, updated_at "
            + "FROM faq_chitchat WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_INSERT =
            "INSERT INTO faq_chitchat (tenant_id, question, answer, sort_no, enabled) VALUES (?, ?, ?, ?, ?)";

    private static final String SQL_UPDATE = "UPDATE faq_chitchat SET question = ?, answer = ?, sort_no = ?, "
            + "enabled = ? WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_ENABLE =
            "UPDATE faq_chitchat SET enabled = ? WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_SOFT_DELETE =
            "UPDATE faq_chitchat SET deleted = 1 WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_ENABLED = "SELECT question, answer FROM faq_chitchat "
            + "WHERE tenant_id = ? AND enabled = 1 AND deleted = 0 ORDER BY sort_no, id";

    private final JdbcTemplate jdbcTemplate;
    private final ApplicationEventPublisher eventPublisher;
    private final Map<Long, List<ChitchatEntry>> cache = new ConcurrentHashMap<>();

    public ChitchatService(JdbcTemplate jdbcTemplate, ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.eventPublisher = eventPublisher;
    }

    @Override
    public String name() {
        return "chitchat";
    }

    @Override
    public int order() {
        return 100;
    }

    @Override
    public boolean enabled() {
        return true;
    }

    @Override
    public Optional<String> match(long tenantId, String question) {
        String normalized = TextNormalizer.normalize(question);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        for (ChitchatEntry entry : enabledEntries(tenantId)) {
            String expect = entry.normalizedQuestion();
            if (expect.equals(normalized) || normalized.contains(expect) || expect.contains(normalized)) {
                return Optional.of(entry.answer());
            }
        }
        return Optional.empty();
    }

    public List<ChitchatView> list(long tenantId) {
        return jdbcTemplate.query(SQL_LIST, ROW_MAPPER, tenantId);
    }

    public ChitchatView require(long tenantId, long id) {
        List<ChitchatView> rows = jdbcTemplate.query(SQL_FIND, ROW_MAPPER, tenantId, id);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "闲聊不存在：" + id);
        }
        return rows.get(0);
    }

    public long create(long tenantId, ChitchatCommand command, String operator) {
        ChitchatCommand cmd = normalize(command);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(
                connection -> {
                    PreparedStatement ps = connection.prepareStatement(SQL_INSERT, new String[] {"id"});
                    ps.setLong(1, tenantId);
                    ps.setString(2, cmd.question());
                    ps.setString(3, cmd.answer());
                    ps.setInt(4, cmd.sortNo());
                    ps.setBoolean(5, cmd.enabled());
                    return ps;
                },
                keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "创建闲聊失败：未获取到主键");
        }
        long id = key.longValue();
        invalidate(tenantId);
        audit(
                tenantId,
                AuditAction.CHITCHAT_CREATE,
                id,
                "question=" + cmd.question() + ",enabled=" + cmd.enabled(),
                operator);
        return id;
    }

    public void update(long tenantId, long id, ChitchatCommand command, String operator) {
        require(tenantId, id);
        ChitchatCommand cmd = normalize(command);
        jdbcTemplate.update(SQL_UPDATE, cmd.question(), cmd.answer(), cmd.sortNo(), cmd.enabled(), tenantId, id);
        invalidate(tenantId);
        audit(
                tenantId,
                AuditAction.CHITCHAT_UPDATE,
                id,
                "question=" + cmd.question() + ",enabled=" + cmd.enabled(),
                operator);
    }

    public void setEnabled(long tenantId, long id, boolean enabled, String operator) {
        require(tenantId, id);
        jdbcTemplate.update(SQL_ENABLE, enabled, tenantId, id);
        invalidate(tenantId);
        audit(tenantId, AuditAction.CHITCHAT_UPDATE, id, "enabled=" + enabled, operator);
    }

    public void delete(long tenantId, long id, String operator) {
        require(tenantId, id);
        jdbcTemplate.update(SQL_SOFT_DELETE, tenantId, id);
        invalidate(tenantId);
        audit(tenantId, AuditAction.CHITCHAT_DELETE, id, "softDelete=true", operator);
    }

    private List<ChitchatEntry> enabledEntries(long tenantId) {
        return cache.computeIfAbsent(tenantId, this::loadEnabled);
    }

    private List<ChitchatEntry> loadEnabled(long tenantId) {
        return jdbcTemplate.query(
                SQL_ENABLED,
                (rs, rowNum) ->
                        new ChitchatEntry(TextNormalizer.normalize(rs.getString("question")), rs.getString("answer")),
                tenantId);
    }

    private void invalidate(long tenantId) {
        cache.remove(tenantId);
    }

    private ChitchatCommand normalize(ChitchatCommand raw) {
        String question = raw.question() == null ? "" : raw.question().trim();
        if (question.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "闲聊问句不能为空");
        }
        if (question.length() > MAX_QUESTION) {
            throw new BizException(ErrorCode.PARAM_INVALID, "闲聊问句不能超过 " + MAX_QUESTION + " 字");
        }
        String answer = raw.answer() == null ? "" : raw.answer().trim();
        if (answer.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "闲聊回复不能为空");
        }
        if (answer.length() > MAX_ANSWER) {
            throw new BizException(ErrorCode.PARAM_INVALID, "闲聊回复不能超过 " + MAX_ANSWER + " 字");
        }
        return new ChitchatCommand(
                question, answer, raw.sortNo() == null ? 0 : raw.sortNo(), raw.enabled() == null || raw.enabled());
    }

    private void audit(long tenantId, AuditAction action, long id, String detail, String operator) {
        eventPublisher.publishEvent(new FaqAuditEvent(
                tenantId, action.name(), "chitchat:" + id, detail, operator == null ? "admin" : operator));
    }

    private static final RowMapper<ChitchatView> ROW_MAPPER = (rs, rowNum) -> {
        Timestamp created = rs.getTimestamp("created_at");
        Timestamp updated = rs.getTimestamp("updated_at");
        return new ChitchatView(
                rs.getLong("id"),
                rs.getString("question"),
                rs.getString("answer"),
                rs.getInt("sort_no"),
                rs.getBoolean("enabled"),
                created == null ? null : created.toLocalDateTime(),
                updated == null ? null : updated.toLocalDateTime());
    };

    /** 新增/修改入参。enabled 为空按 true 处理。 */
    public record ChitchatCommand(String question, String answer, Integer sortNo, Boolean enabled) {}

    /** 管理台列表视图。 */
    public record ChitchatView(
            long id,
            String question,
            String answer,
            int sortNo,
            boolean enabled,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    private record ChitchatEntry(String normalizedQuestion, String answer) {}
}
