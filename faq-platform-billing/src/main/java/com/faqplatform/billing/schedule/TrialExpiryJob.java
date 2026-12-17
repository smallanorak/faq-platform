package com.faqplatform.billing.schedule;

import com.faqplatform.billing.service.BillingService;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 试用到期降档：把过了 trial_ends_at 的 TRIAL 租户降到 FREE。
 *
 * <p>每天凌晨跑一次，单租户失败只跳过该租户，不影响整批。降档不删任何数据，
 * 只改套餐、QPS、FAQ 上限并清空到期时间。</p>
 *
 * @deprecated 试用档已下线，注册即 FREE 且无到期时间；仅在兼容历史数据时由
 *     {@code faq.billing.trial-expiry-enabled=true} 显式开启，后续版本删除。
 */
@Deprecated
public class TrialExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(TrialExpiryJob.class);

    private final JdbcTemplate jdbc;
    private final BillingService billingService;
    private final String trialPlan;

    public TrialExpiryJob(JdbcTemplate jdbc, BillingService billingService) {
        this(jdbc, billingService, "TRIAL");
    }

    public TrialExpiryJob(JdbcTemplate jdbc, BillingService billingService, String trialPlan) {
        this.jdbc = jdbc;
        this.billingService = billingService;
        this.trialPlan = trialPlan == null || trialPlan.isBlank() ? "TRIAL" : trialPlan.trim();
    }

    @Scheduled(cron = "${faq.billing.trial-expiry-cron:0 30 1 * * ?}")
    public void run() {
        List<Long> tenants = jdbc.queryForList(
                "SELECT id FROM tenant WHERE deleted = 0 AND status = 'ENABLED' AND plan_code = ? "
                        + "AND trial_ends_at IS NOT NULL AND trial_ends_at <= CURRENT_TIMESTAMP(3)",
                Long.class,
                trialPlan);
        if (tenants.isEmpty()) {
            return;
        }
        BillingService.PlanView free = billingService.plan("FREE").orElse(null);
        if (free == null) {
            log.warn("试用到期降档跳过：plan 表缺少 FREE，待执行 V25 迁移");
            return;
        }
        int downgraded = 0;
        for (Long tenantId : tenants) {
            try {
                billingService.downgradeToFree(tenantId, free);
                downgraded++;
            } catch (RuntimeException e) {
                log.warn("租户 {} 试用降档失败，留待下次重试", tenantId, e);
            }
        }
        log.info("试用到期降档完成：到期 {} 个，成功 {} 个 → FREE", tenants.size(), downgraded);
    }
}
