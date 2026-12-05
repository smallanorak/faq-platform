package com.faqplatform.statistic;

import com.faqplatform.core.spi.TokenQuotaGuard;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 租户生成 token 配额的 JDBC 实现：额度读 {@code tenant.daily_token_limit}，
 * 当日已用读 {@code qa_call_log} 的 prompt / completion 两列合计。
 *
 * <p>只统计生成请求（两列非空的记录），FAQ 直出与兜底不消耗额度。查询失败返回 null，
 * 由 Pipeline 放行而不是拦下问答：配额是运营护栏，不能让一次统计抖动变成问答故障。</p>
 *
 * <p>每天零点由 {@code created_at >= 当天 00:00} 自然翻篇，不需要清零任务。</p>
 */
public class JdbcTokenQuotaGuard implements TokenQuotaGuard {

    private static final Logger log = LoggerFactory.getLogger(JdbcTokenQuotaGuard.class);

    private static final String SQL_QUOTA = "SELECT t.daily_token_limit, "
            + "COALESCE(SUM(l.prompt_tokens), 0) + COALESCE(SUM(l.completion_tokens), 0) AS used_today "
            + "FROM tenant t "
            + "LEFT JOIN qa_call_log l ON l.tenant_id = t.id AND l.created_at >= ? "
            + "WHERE t.id = ? AND t.deleted = 0 "
            + "GROUP BY t.id, t.daily_token_limit";

    private final JdbcTemplate jdbcTemplate;

    public JdbcTokenQuotaGuard(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public TokenQuota quotaOf(Long tenantId) {
        if (tenantId == null) {
            return null;
        }
        Timestamp today = Timestamp.valueOf(LocalDate.now().atStartOfDay());
        try {
            List<TokenQuota> rows = jdbcTemplate.query(
                    SQL_QUOTA,
                    (rs, rowNum) -> new TokenQuota(rs.getLong("daily_token_limit"), rs.getLong("used_today")),
                    today,
                    tenantId);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (RuntimeException ex) {
            // 统计查询失败不拦截生成，只记日志，避免配额护栏拖垮问答
            log.warn("[tenant={}] 查询当日 token 配额失败，本次不限制生成：{}", tenantId, ex.getMessage());
            return null;
        }
    }
}
