package com.faqplatform.billing.schedule;

import com.faqplatform.billing.service.BillingService;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 付费套餐到期降档：过了到期时间再宽限若干天，仍未续费就从付费套餐降到 FREE。
 *
 * <p>宽限期内 {@code JdbcTenantRegistry} 仍放行，避免到期瞬间断服；宽限结束后由本任务统一降档，
 * 租户数据、余额、FAQ 全部保留。</p>
 */
public class SubscriptionExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionExpiryJob.class);

    private final JdbcTemplate jdbc;
    private final BillingService billingService;
    private final int graceDays;

    public SubscriptionExpiryJob(JdbcTemplate jdbc, BillingService billingService, int graceDays) {
        this.jdbc = jdbc;
        this.billingService = billingService;
        this.graceDays = Math.max(graceDays, 0);
    }

    @Scheduled(cron = "${faq.billing.subscription-expiry-cron:0 45 1 * * ?}")
    public void run() {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(graceDays);
        List<Long> tenants = jdbc.queryForList(
                "SELECT id FROM tenant WHERE deleted = 0 AND status = 'ENABLED' "
                        + "AND expire_at IS NOT NULL AND expire_at <= ? AND plan_code NOT IN ('FREE','TRIAL')",
                Long.class,
                Timestamp.valueOf(cutoff));
        if (tenants.isEmpty()) {
            return;
        }
        BillingService.PlanView free = billingService.plan("FREE").orElse(null);
        if (free == null) {
            log.warn("付费到期降档跳过：plan 表缺少 FREE");
            return;
        }
        int downgraded = 0;
        for (Long tenantId : tenants) {
            try {
                billingService.downgradeToFree(tenantId, free);
                downgraded++;
            } catch (RuntimeException e) {
                log.warn("租户 {} 付费到期降档失败，留待下次重试", tenantId, e);
            }
        }
        log.info("付费到期降档完成：宽限 {} 天，到期 {} 个，成功 {} 个 → FREE", graceDays, tenants.size(), downgraded);
    }
}
