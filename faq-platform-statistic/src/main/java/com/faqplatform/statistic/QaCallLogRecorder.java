package com.faqplatform.statistic;

import com.faqplatform.core.event.AnswerCompletedEvent;
import com.faqplatform.core.event.FeedbackEvent;
import com.faqplatform.core.model.AnswerResult;
import com.faqplatform.core.model.FaqHit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 问答埋点落库。埋点失败只告警，不影响主流程。
 */
public class QaCallLogRecorder {

    private static final Logger log = LoggerFactory.getLogger(QaCallLogRecorder.class);

    private static final String SQL_CALL_LOG = "INSERT INTO qa_call_log "
            + "(tenant_id, app_id, trace_id, question, source, top_score, hit_faq_id, cost_ms) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SQL_FEEDBACK = "INSERT INTO faq_feedback "
            + "(tenant_id, trace_id, faq_id, useful, remark) VALUES (?, ?, ?, ?, ?)";

    private final JdbcTemplate jdbcTemplate;

    public QaCallLogRecorder(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @EventListener
    public void onAnswerCompleted(AnswerCompletedEvent event) {
        AnswerResult result = event.result();
        FaqHit top = result.hits().isEmpty() ? null : result.hits().get(0);
        try {
            jdbcTemplate.update(SQL_CALL_LOG,
                    event.tenantId(),
                    event.appId(),
                    result.traceId(),
                    truncate(event.question(), 500),
                    result.source().name(),
                    top == null ? 0D : top.score(),
                    top == null ? null : top.faqId(),
                    result.costMs());
        } catch (RuntimeException ex) {
            log.warn("[tenant={}][trace={}] 问答埋点写入失败：{}",
                    event.tenantId(), result.traceId(), ex.getMessage());
        }
    }

    @EventListener
    public void onFeedback(FeedbackEvent event) {
        try {
            jdbcTemplate.update(SQL_FEEDBACK, event.tenantId(), event.traceId(), event.faqId(),
                    event.useful() ? 1 : 0, truncate(event.remark(), 500));
        } catch (RuntimeException ex) {
            log.warn("[tenant={}][trace={}] 反馈写入失败：{}", event.tenantId(), event.traceId(), ex.getMessage());
        }
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
