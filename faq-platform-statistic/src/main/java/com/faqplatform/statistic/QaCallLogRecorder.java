package com.faqplatform.statistic;

import com.faqplatform.core.event.AnswerCompletedEvent;
import com.faqplatform.core.event.FeedbackEvent;
import com.faqplatform.core.model.AnswerResult;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.LlmUsage;
import com.faqplatform.core.text.PiiMasker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;

/**
 * 问答埋点落库。埋点失败只告警，不影响主流程。
 * <p>两个监听方法都跑在 {@code qaEventListener} 线程池上：主链路的 publishEvent 只是投递任务，
 * 不会被一次 INSERT 的延迟或数据库抖动拖住。事件里自带 tenantId，不依赖 ThreadLocal。</p>
 */
public class QaCallLogRecorder {

    private static final Logger log = LoggerFactory.getLogger(QaCallLogRecorder.class);

    private static final String SQL_CALL_LOG = "INSERT INTO qa_call_log "
            + "(tenant_id, app_id, trace_id, question, source, top_score, hit_faq_id, cost_ms, "
            + "prompt_tokens, completion_tokens) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SQL_FEEDBACK =
            "INSERT INTO faq_feedback " + "(tenant_id, trace_id, faq_id, useful, remark) VALUES (?, ?, ?, ?, ?)";

    /** 被拦截提问的落库占位，不带原文。 */
    static final String REJECTED_MARK = "[已拦截]";

    private final JdbcTemplate jdbcTemplate;

    public QaCallLogRecorder(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Async("qaEventListener")
    @EventListener
    public void onAnswerCompleted(AnswerCompletedEvent event) {
        AnswerResult result = event.result();
        FaqHit top = result.hits().isEmpty() ? null : result.hits().get(0);
        LlmUsage usage = result.usage();
        try {
            jdbcTemplate.update(
                    SQL_CALL_LOG,
                    event.tenantId(),
                    event.appId(),
                    result.traceId(),
                    loggableQuestion(event.question(), result.source()),
                    result.source().name(),
                    top == null ? 0D : top.score(),
                    top == null ? null : top.faqId(),
                    result.costMs(),
                    usage == null ? null : usage.promptTokens(),
                    usage == null ? null : usage.completionTokens());
        } catch (RuntimeException ex) {
            log.warn("[tenant={}][trace={}] 问答埋点写入失败：{}", event.tenantId(), result.traceId(), ex.getMessage());
        }
    }

    @Async("qaEventListener")
    @EventListener
    public void onFeedback(FeedbackEvent event) {
        try {
            jdbcTemplate.update(
                    SQL_FEEDBACK,
                    event.tenantId(),
                    event.traceId(),
                    event.faqId(),
                    event.useful() ? 1 : 0,
                    truncate(event.remark(), 500));
        } catch (RuntimeException ex) {
            log.warn("[tenant={}][trace={}] 反馈写入失败：{}", event.tenantId(), event.traceId(), ex.getMessage());
        }
    }

    /**
     * 被安全策略拒绝的提问不落原文。命中敏感词的文本本身就是敏感数据，原样入库等于
     * 把违规内容长期保存在自己的库表里——既扩大了泄露面，也让合规审计说不清。
     * 只保留标记与长度，足以统计拦截量与输入规模，又不留原文。
     */
    static String loggableQuestion(String question, AnswerResult.Source source) {
        if (source == AnswerResult.Source.REJECTED) {
            return REJECTED_MARK + " 长度=" + (question == null ? 0 : question.length());
        }
        // 运行期过滤阶段已经打过码，这里再兜一层：日志是长期留存，号码不该跟着落进来
        return truncate(PiiMasker.mask(question).text(), 500);
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
