package com.faqplatform.statistic;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 数据保留清理：按租户 {@code tenant.data_retention_days} 删除过期的问答明细。
 *
 * <p>只删 {@code qa_call_log} 明细，不删日聚合、账单、余额流水与审计：聚合与账单是计费凭证，
 * 明细用于排障与内容追溯，超过保留期即可清理。默认关闭，由部署方显式打开。</p>
 *
 * <p>单租户删除量按天分批，避免一次大事务锁表；每批最多 {@value #BATCH_SIZE} 行。</p>
 */
public class DataRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(DataRetentionJob.class);
    private static final int BATCH_SIZE = 5_000;

    private final JdbcTemplate jdbc;

    public DataRetentionJob(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Scheduled(cron = "${faq.retention.cron:0 30 3 * * ?}")
    public void run() {
        List<TenantRetention> tenants = jdbc.query(
                "SELECT id, data_retention_days FROM tenant WHERE deleted = 0 AND data_retention_days > 0",
                (rs, i) -> new TenantRetention(rs.getLong("id"), rs.getInt("data_retention_days")));
        long deleted = 0;
        for (TenantRetention tenant : tenants) {
            LocalDateTime cutoff = LocalDateTime.now().minusDays(tenant.days());
            try {
                deleted += purge(tenant.id(), cutoff);
            } catch (RuntimeException e) {
                log.warn("租户 {} 数据清理失败，留待下次重试", tenant.id(), e);
            }
        }
        // 支付回调原文只用于排障，固定保留 90 天，不跟随租户业务数据保留期
        int notifyDeleted = 0;
        try {
            notifyDeleted = jdbc.update(
                    "DELETE FROM payment_notify_log WHERE created_at < ?",
                    Timestamp.valueOf(LocalDateTime.now().minusDays(90)));
        } catch (RuntimeException e) {
            log.warn("支付回调日志清理跳过：{}", e.getMessage());
        }
        log.info("数据保留清理完成：租户 {} 个，问答明细 {} 条，支付回调日志 {} 条", tenants.size(), deleted, notifyDeleted);
    }

    private long purge(long tenantId, LocalDateTime cutoff) {
        long total = 0;
        while (true) {
            int rows = jdbc.update(
                    "DELETE FROM qa_call_log WHERE tenant_id = ? AND created_at < ? ORDER BY id LIMIT ?",
                    tenantId,
                    Timestamp.valueOf(cutoff),
                    BATCH_SIZE);
            total += rows;
            if (rows < BATCH_SIZE) {
                return total;
            }
        }
    }

    private record TenantRetention(long id, int days) {}
}
