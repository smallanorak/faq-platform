package com.faqplatform.faq.repository;

import com.faqplatform.core.model.LlmTurn;
import com.faqplatform.core.spi.SessionTurnStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 基于 JdbcTemplate 的会话轮次存储。
 *
 * <p>所有 SQL 显式携带 tenant_id：sessionId 由接入方传入，不能作为隔离依据——
 * 两个租户使用相同的 sessionId 时必须互不可见。</p>
 */
public class JdbcSessionTurnStore implements SessionTurnStore {

    /** 注入提示词的历史答案截断长度。历史只要够模型理解指代，不需要全文。 */
    private static final int HISTORY_ANSWER_CHARS = 300;

    /** 单轮入库答案上限，防止模型输出异常长文本把表撑大。 */
    private static final int STORED_ANSWER_CHARS = 4000;

    private static final String SQL_RECENT = "SELECT question, answer FROM qa_session_turn"
            + " WHERE tenant_id = ? AND session_id = ? ORDER BY id DESC LIMIT ?";

    private static final String SQL_MAX_TURN =
            "SELECT COALESCE(MAX(turn_no), 0) FROM qa_session_turn" + " WHERE tenant_id = ? AND session_id = ?";

    private static final String SQL_INSERT = "INSERT INTO qa_session_turn"
            + " (tenant_id, session_id, turn_no, question, answer, source, trace_id)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?)";

    private final JdbcTemplate jdbcTemplate;

    public JdbcSessionTurnStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public List<LlmTurn> recentTurns(Long tenantId, String sessionId, int limit) {
        if (tenantId == null || sessionId == null || sessionId.isBlank() || limit <= 0) {
            return List.of();
        }
        List<LlmTurn> turns = jdbcTemplate.query(
                SQL_RECENT,
                (rs, rowNum) ->
                        new LlmTurn(rs.getString("question"), truncate(rs.getString("answer"), HISTORY_ANSWER_CHARS)),
                tenantId,
                sessionId,
                limit);
        if (turns.isEmpty()) {
            return List.of();
        }
        // SQL 按 id 倒序取最近 N 条，注入提示词时按时间正序更符合对话结构
        List<LlmTurn> ordered = new ArrayList<>(turns);
        Collections.reverse(ordered);
        return List.copyOf(ordered);
    }

    @Override
    public void append(Long tenantId, String sessionId, String question, String answer, String source) {
        if (tenantId == null || sessionId == null || sessionId.isBlank() || question == null || answer == null) {
            return;
        }
        Integer maxTurn = jdbcTemplate.queryForObject(SQL_MAX_TURN, Integer.class, tenantId, sessionId);
        int turnNo = (maxTurn == null ? 0 : maxTurn) + 1;
        jdbcTemplate.update(
                SQL_INSERT,
                tenantId,
                sessionId,
                turnNo,
                truncate(question, 500),
                truncate(answer, STORED_ANSWER_CHARS),
                source,
                null);
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
