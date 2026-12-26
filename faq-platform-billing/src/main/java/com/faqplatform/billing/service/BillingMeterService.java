package com.faqplatform.billing.service;

import com.faqplatform.core.billing.UsageMeterPort;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * 计费计量：问答返回前同步落一次事件，再累加到日汇总。
 *
 * <p>事件表以 {@code tenant_id + trace_id} 唯一，重复调用不会重复计费；
 * 日汇总只做累加，账单生成从日汇总读数。统计模块的异步队列不再承担计费职责。</p>
 */
public class BillingMeterService implements UsageMeterPort {

    private static final Logger log = LoggerFactory.getLogger(BillingMeterService.class);

    private static final String SQL_EVENT = "INSERT INTO billing_meter_event "
            + "(tenant_id, trace_id, calls, model_tier, prompt_tokens, completion_tokens, source, stat_date) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SQL_DAILY = "INSERT INTO billing_meter_daily "
            + "(tenant_id, stat_date, calls, prompt_tokens, completion_tokens, "
            + "platform_tokens, stable_tokens, custom_tokens, amount_cent) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0) "
            + "ON DUPLICATE KEY UPDATE calls = calls + VALUES(calls), "
            + "prompt_tokens = prompt_tokens + VALUES(prompt_tokens), "
            + "completion_tokens = completion_tokens + VALUES(completion_tokens), "
            + "platform_tokens = platform_tokens + VALUES(platform_tokens), "
            + "stable_tokens = stable_tokens + VALUES(stable_tokens), "
            + "custom_tokens = custom_tokens + VALUES(custom_tokens), "
            + "updated_at = CURRENT_TIMESTAMP(3)";

    private final JdbcTemplate jdbc;
    private final BillingService billing;

    public BillingMeterService(JdbcTemplate jdbc, BillingService billing) {
        this.jdbc = jdbc;
        this.billing = billing;
    }

    @Override
    @Transactional
    public ReserveOutcome reserve(long tenantId, String traceId) {
        if (tenantId <= 0) {
            return ReserveOutcome.ALLOWED;
        }
        BillingService.PlanView plan = billing.currentPlan(tenantId).orElse(null);
        if (plan == null) {
            return ReserveOutcome.ALLOWED;
        }
        BillingService.CycleUsage usage = billing.cycleUsage(tenantId);
        boolean withinCalls = plan.includedCalls() <= 0 || usage.usedCalls() < plan.includedCalls();
        boolean withinTokens = plan.includedTokens() <= 0 || usage.usedTokens() < plan.includedTokens();
        if ("TIME".equals(plan.billingMode())) {
            // 套餐内含额度内不占用预授权；只有可能产生超额费时才预留
            if (withinCalls && withinTokens) {
                return ReserveOutcome.ALLOWED;
            }
            // 免费档是硬上限：超额单价为 0，充钱也买不到超额用量，只能升级套餐
            if ("FREE".equals(plan.code()) && plan.overageCallsCent() <= 0 && plan.overageTokensCent() <= 0) {
                return ReserveOutcome.QUOTA_EXCEEDED;
            }
        }
        long estimate = Math.max(1L, ceilDiv(plan.overageCallsCent(), 100L) + ceilDiv(plan.overageTokensCent(), 100L));
        String reservationTrace =
                traceId == null || traceId.isBlank() ? "reserve-" + java.util.UUID.randomUUID() : traceId;
        try {
            ensureAccount(tenantId);
            // 锁账户行：并发请求按同一份可用额度串行预留，避免各自都看到旧余额
            jdbc.queryForObject("SELECT id FROM billing_account WHERE tenant_id = ? FOR UPDATE", Long.class, tenantId);
            if (billing.availableCent(tenantId) < estimate) {
                return ReserveOutcome.BALANCE_INSUFFICIENT;
            }
            jdbc.update(
                    "INSERT INTO billing_reservation (tenant_id, trace_id, reserved_cent, status, expires_at) "
                            + "VALUES (?, ?, ?, 'RESERVED', ?) "
                            + "ON DUPLICATE KEY UPDATE reserved_cent = reserved_cent",
                    tenantId,
                    reservationTrace,
                    estimate,
                    Timestamp.valueOf(LocalDateTime.now().plusMinutes(5)));
            return ReserveOutcome.ALLOWED;
        } catch (DataAccessException missingAccountTable) {
            log.warn("[tenant={}] 预授权表不可用，本次跳过预留：{}", tenantId, missingAccountTable.getMessage());
            return ReserveOutcome.ALLOWED;
        }
    }

    private void ensureAccount(long tenantId) {
        try {
            jdbc.update("INSERT INTO billing_account (tenant_id) VALUES (?)", tenantId);
        } catch (DuplicateKeyException ignored) {
            // 账户已存在
        }
    }

    private static long ceilDiv(long value, long divisor) {
        return value <= 0 ? 0 : (value + divisor - 1) / divisor;
    }

    @Override
    @Transactional
    public void record(UsageEvent event) {
        recordAt(event, LocalDate.now());
    }

    /**
     * 指定计费日写入。历史回填必须使用原始统计日，不能让补录数据落到今天。
     */
    @Transactional
    public void recordAt(UsageEvent event, LocalDate statDate) {
        if (event == null || event.tenantId() <= 0) {
            return;
        }
        if (statDate == null) {
            statDate = LocalDate.now();
        }
        String traceId = event.traceId() == null || event.traceId().isBlank()
                ? "meter-" + java.util.UUID.randomUUID()
                : event.traceId();
        // 档位在写入时定死：租户中途切档，历史数据仍按当时口径留在对应桶里，不回算
        String tier = normalizeTier(billing.modelTier(event.tenantId()));
        long prompt = Math.max(event.promptTokens(), 0);
        long completion = Math.max(event.completionTokens(), 0);
        long tokens = prompt + completion;
        try {
            jdbc.update(
                    SQL_EVENT,
                    event.tenantId(),
                    traceId,
                    Math.max(event.calls(), 0),
                    tier,
                    prompt,
                    completion,
                    event.source() == null ? "UNKNOWN" : event.source(),
                    Date.valueOf(statDate));
        } catch (DuplicateKeyException duplicate) {
            log.debug("[tenant={}][trace={}] 计量事件已存在，忽略重复上报", event.tenantId(), traceId);
            return;
        }
        jdbc.update(
                SQL_DAILY,
                event.tenantId(),
                Date.valueOf(statDate),
                Math.max(event.calls(), 0),
                prompt,
                completion,
                "BASIC".equals(tier) ? tokens : 0,
                "STABLE".equals(tier) ? tokens : 0,
                "CUSTOM".equals(tier) ? tokens : 0);
        jdbc.update(
                "UPDATE billing_reservation SET status = 'SETTLED', updated_at = CURRENT_TIMESTAMP(3) "
                        + "WHERE tenant_id = ? AND trace_id = ? AND status = 'RESERVED'",
                event.tenantId(),
                traceId);
    }

    /** 只认三种档位，未知值按保底档计，避免脏数据把 token 计成免费或双倍。 */
    private static String normalizeTier(String tier) {
        if (tier == null) {
            return "BASIC";
        }
        String upper = tier.trim().toUpperCase();
        return "STABLE".equals(upper) || "CUSTOM".equals(upper) ? upper : "BASIC";
    }
}
