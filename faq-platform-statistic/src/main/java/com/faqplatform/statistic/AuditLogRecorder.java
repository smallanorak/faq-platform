package com.faqplatform.statistic;

import com.faqplatform.core.event.FaqAuditEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 审计日志落库：FAQ 增删改、发布、回滚、导入都会留痕。
 * <p>与埋点一样，审计写入失败只告警，不影响主流程。</p>
 */
public class AuditLogRecorder {

    private static final Logger log = LoggerFactory.getLogger(AuditLogRecorder.class);

    private static final String SQL_INSERT =
            "INSERT INTO audit_log " + "(tenant_id, operator, action, target, detail) VALUES (?, ?, ?, ?, ?)";

    private final JdbcTemplate jdbcTemplate;

    public AuditLogRecorder(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @EventListener
    public void onAudit(FaqAuditEvent event) {
        try {
            jdbcTemplate.update(
                    SQL_INSERT,
                    event.tenantId(),
                    event.operator(),
                    event.action(),
                    event.target(),
                    truncate(event.detail(), 2000));
        } catch (RuntimeException ex) {
            log.warn("[tenant={}] 审计日志写入失败：{}", event.tenantId(), ex.getMessage());
        }
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
