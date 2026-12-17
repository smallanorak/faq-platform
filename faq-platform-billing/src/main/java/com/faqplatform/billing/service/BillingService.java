package com.faqplatform.billing.service;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.annotation.Transactional;

/**
 * 套餐、订阅、余额流水与账单。
 *
 * <p>余额只有一条写入路径：{@link #credit}，它要求幂等键唯一，重复回调/重复核销不会重复加钱。
 * 订阅支付不加余额，直接激活订阅——否则 TIME 套餐用户会同时拥有一笔可提现的余额。</p>
 */
public class BillingService {

    private static final Logger log = LoggerFactory.getLogger(BillingService.class);

    /** token 计价单位：单价一律按「分 / 百万 token」配置，不足一个单位按一个单位向上取整。 */
    private static final long TOKENS_PER_UNIT = 1_000_000L;

    private static final RowMapper<PlanView> PLAN_MAPPER = (rs, i) -> new PlanView(
            rs.getString("code"),
            rs.getString("name"),
            rs.getString("billing_mode"),
            rs.getLong("price_cent"),
            rs.getString("period"),
            rs.getLong("included_calls"),
            rs.getLong("included_tokens"),
            rs.getLong("overage_calls_cent"),
            rs.getLong("overage_tokens_cent"),
            rs.getInt("max_qps"),
            rs.getInt("max_faq"),
            rs.getBoolean("allow_custom_model"),
            rs.getInt("trial_days"),
            rs.getBoolean("allow_stable_model"),
            rs.getInt("stable_token_multiplier"));

    private static final RowMapper<SubscriptionView> SUB_MAPPER = (rs, i) -> new SubscriptionView(
            rs.getString("plan_code"),
            rs.getString("status"),
            toInstant(rs.getTimestamp("start_at")),
            toInstant(rs.getTimestamp("end_at")),
            rs.getBoolean("auto_renew"),
            rs.getBoolean("cancel_at_period_end"),
            toInstant(rs.getTimestamp("canceled_at")));

    private static final RowMapper<BillView> BILL_MAPPER = (rs, i) -> new BillView(
            rs.getLong("id"),
            rs.getString("period"),
            rs.getString("billing_mode"),
            rs.getLong("calls"),
            rs.getLong("tokens"),
            rs.getLong("amount_cent"),
            rs.getLong("paid_cent"),
            rs.getString("status"),
            toInstant(rs.getTimestamp("issued_at")),
            toInstant(rs.getTimestamp("paid_at")));

    private static final RowMapper<LedgerView> LEDGER_MAPPER = (rs, i) -> new LedgerView(
            rs.getLong("id"),
            rs.getString("type"),
            rs.getLong("amount_cent"),
            rs.getLong("balance_after_cent"),
            rs.getString("ref_type"),
            rs.getString("ref_id"),
            rs.getString("remark"),
            toInstant(rs.getTimestamp("created_at")));

    private final JdbcTemplate jdbc;

    public BillingService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<PlanView> plans() {
        return jdbc.query(
                "SELECT * FROM plan WHERE deleted = 0 AND status = 'ENABLED' ORDER BY sort_no, id", PLAN_MAPPER);
    }

    public Optional<PlanView> plan(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        List<PlanView> rows = jdbc.query("SELECT * FROM plan WHERE code = ? AND deleted = 0", PLAN_MAPPER, code.trim());
        return rows.stream().findFirst();
    }

    /** 当前生效订阅：已过期/已关闭的订阅不再参与套餐判定，避免降档后被旧订阅覆盖。 */
    public Optional<SubscriptionView> subscription(long tenantId) {
        List<SubscriptionView> rows = jdbc.query(
                "SELECT * FROM subscription WHERE tenant_id = ? AND deleted = 0 "
                        + "AND status IN ('TRIAL','ACTIVE') ORDER BY id DESC LIMIT 1",
                SUB_MAPPER,
                tenantId);
        return rows.stream().findFirst();
    }

    /** 当前生效套餐：优先看订阅，其次回落到租户上的 plan_code（试用期/历史数据）。 */
    public Optional<PlanView> currentPlan(long tenantId) {
        Optional<SubscriptionView> sub = subscription(tenantId);
        if (sub.isPresent()) {
            Optional<PlanView> p = plan(sub.get().planCode());
            if (p.isPresent()) {
                return p;
            }
        }
        List<String> codes =
                jdbc.query("SELECT plan_code FROM tenant WHERE id = ?", (rs, i) -> rs.getString(1), tenantId);
        return codes.isEmpty() ? Optional.empty() : plan(codes.get(0));
    }

    /** 本周期用量：TIME 套餐以订阅起始日为界，TRAFFIC/无订阅按自然月。 */
    public CycleUsage cycleUsage(long tenantId) {
        PlanView plan = currentPlan(tenantId).orElse(null);
        LocalDateTime start;
        LocalDateTime end;
        Optional<SubscriptionView> sub = subscription(tenantId);
        if (sub.isPresent() && sub.get().startAt() != null && "TIME".equals(plan == null ? "" : plan.billingMode())) {
            start = LocalDateTime.ofInstant(sub.get().startAt(), java.time.ZoneId.systemDefault());
            end = sub.get().endAt() == null
                    ? LocalDateTime.now().plusYears(1)
                    : LocalDateTime.ofInstant(sub.get().endAt(), java.time.ZoneId.systemDefault());
        } else {
            start = LocalDate.now().withDayOfMonth(1).atStartOfDay();
            end = start.plusMonths(1);
        }
        UsageTotals used = usageTotals(tenantId, start.toLocalDate(), end.toLocalDate());
        String tier = modelTier(tenantId);
        return new CycleUsage(
                plan,
                used.calls(),
                billableTokens(used, plan),
                used.platformTokens(),
                used.stableTokens(),
                used.customTokens(),
                tier,
                start.toInstant(java.time.ZoneOffset.UTC),
                end.toInstant(java.time.ZoneOffset.UTC));
    }

    /**
     * 计费口径 token：平台保底按 1 份算，稳定档按套餐倍率折算，自有模型不计费。
     *
     * <p>倍率只折算额度消耗，不改变单价——单价本身已经是「分 / 百万 token」的统一口径，
     * 稳定档的溢价通过多消耗额度体现，避免出现两套单价再相乘的歧义。</p>
     */
    private static long billableTokens(UsageTotals used, PlanView plan) {
        int multiplier = plan == null ? 100 : Math.max(plan.stableTokenMultiplier(), 100);
        return used.platformTokens() + ceilDiv(used.stableTokens() * multiplier, 100);
    }

    /** 租户当前模型档位：BASIC/STABLE/CUSTOM；旧库无该列时按 BASIC 处理。 */
    public String modelTier(long tenantId) {
        try {
            List<String> rows =
                    jdbc.query("SELECT model_tier FROM tenant WHERE id = ?", (rs, i) -> rs.getString(1), tenantId);
            String tier = rows.isEmpty() ? null : rows.get(0);
            return tier == null || tier.isBlank() ? "BASIC" : tier;
        } catch (DataAccessException missingColumn) {
            return "BASIC";
        }
    }

    /**
     * 读计费日汇总；计量表缺失来源列时退化为「全部计费 token」，旧库再回落 qa_stat_daily。
     */
    private UsageTotals usageTotals(long tenantId, LocalDate start, LocalDate end) {
        try {
            List<UsageTotals> rows = jdbc.query(
                    "SELECT COALESCE(SUM(calls),0), COALESCE(SUM(platform_tokens),0), "
                            + "COALESCE(SUM(stable_tokens),0), COALESCE(SUM(custom_tokens),0) "
                            + "FROM billing_meter_daily WHERE tenant_id = ? AND stat_date >= ? AND stat_date < ?",
                    (rs, i) -> new UsageTotals(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)),
                    tenantId,
                    Date.valueOf(start),
                    Date.valueOf(end));
            return rows.isEmpty() ? UsageTotals.EMPTY : rows.get(0);
        } catch (DataAccessException missingColumns) {
            return legacyUsageTotals(tenantId, start, end);
        }
    }

    private UsageTotals legacyUsageTotals(long tenantId, LocalDate start, LocalDate end) {
        try {
            List<long[]> rows = jdbc.query(
                    "SELECT COALESCE(SUM(calls),0), COALESCE(SUM(prompt_tokens + completion_tokens),0) "
                            + "FROM billing_meter_daily WHERE tenant_id = ? AND stat_date >= ? AND stat_date < ?",
                    (rs, i) -> new long[] {rs.getLong(1), rs.getLong(2)},
                    tenantId,
                    Date.valueOf(start),
                    Date.valueOf(end));
            return rows.isEmpty() ? UsageTotals.EMPTY : UsageTotals.allBillable(rows.get(0)[0], rows.get(0)[1]);
        } catch (DataAccessException missingMeter) {
            List<long[]> rows = jdbc.query(
                    "SELECT COALESCE(SUM(billable_calls),0), COALESCE(SUM(prompt_tokens + completion_tokens),0) "
                            + "FROM qa_stat_daily WHERE tenant_id = ? AND stat_date >= ? AND stat_date < ?",
                    (rs, i) -> new long[] {rs.getLong(1), rs.getLong(2)},
                    tenantId,
                    Date.valueOf(start),
                    Date.valueOf(end));
            return rows.isEmpty() ? UsageTotals.EMPTY : UsageTotals.allBillable(rows.get(0)[0], rows.get(0)[1]);
        }
    }

    private List<Long> billedTenantIds(YearMonth period) {
        Date start = Date.valueOf(period.atDay(1));
        Date end = Date.valueOf(period.plusMonths(1).atDay(1));
        try {
            return jdbc.queryForList(
                    "SELECT DISTINCT tenant_id FROM billing_meter_daily WHERE stat_date >= ? AND stat_date < ?",
                    Long.class,
                    start,
                    end);
        } catch (DataAccessException missingMeter) {
            return jdbc.queryForList(
                    "SELECT DISTINCT tenant_id FROM qa_stat_daily WHERE stat_date >= ? AND stat_date < ?",
                    Long.class,
                    start,
                    end);
        }
    }

    /** 计费账户授信额度；未建账户/旧库返回 0。 */
    public long creditLimit(long tenantId) {
        return queryLong("SELECT COALESCE(credit_limit_cent,0) FROM billing_account WHERE tenant_id = ?", 0L, tenantId);
    }

    /** 单周期消费上限；0 表示不额外限制。 */
    public long spendCap(long tenantId) {
        return queryLong("SELECT COALESCE(spend_cap_cent,0) FROM billing_account WHERE tenant_id = ?", 0L, tenantId);
    }

    /** 当前有效预授权总额。 */
    public long reservedCent(long tenantId) {
        return queryLong(
                "SELECT COALESCE(SUM(reserved_cent),0) FROM billing_reservation "
                        + "WHERE tenant_id = ? AND status = 'RESERVED' AND expires_at > CURRENT_TIMESTAMP",
                0L,
                tenantId);
    }

    /** 当前周期实时未出账金额，按套餐单价估算。 */
    public long unbilledCent(long tenantId) {
        CycleUsage usage = cycleUsage(tenantId);
        PlanView plan = usage.plan();
        if (plan == null) {
            return 0L;
        }
        if ("TIME".equals(plan.billingMode())) {
            long overCalls = Math.max(usage.usedCalls() - plan.includedCalls(), 0);
            long overTokens = Math.max(usage.usedTokens() - plan.includedTokens(), 0);
            return ceilDiv(overCalls, 1000) * plan.overageCallsCent()
                    + ceilDiv(overTokens, TOKENS_PER_UNIT) * plan.overageTokensCent();
        }
        return ceilDiv(usage.usedCalls(), 1000) * plan.overageCallsCent()
                + ceilDiv(usage.usedTokens(), TOKENS_PER_UNIT) * plan.overageTokensCent();
    }

    /**
     * 可用额度 = 余额 + 授信 - 实时未出账 - 预授权。
     * 该值只用于闸门判断，不直接改余额；真正扣款仍走 {@link #consume}。
     */
    public long availableCent(long tenantId) {
        return balance(tenantId) + creditLimit(tenantId) - unbilledCent(tenantId) - reservedCent(tenantId);
    }

    public boolean spendCapExceeded(long tenantId) {
        long cap = spendCap(tenantId);
        return cap > 0 && unbilledCent(tenantId) >= cap;
    }

    /** 计费账户状态；未建账户按 ENABLED 处理，避免存量租户被误停。 */
    public String accountStatus(long tenantId) {
        try {
            List<String> rows = jdbc.query(
                    "SELECT status FROM billing_account WHERE tenant_id = ?", (rs, i) -> rs.getString(1), tenantId);
            return rows.isEmpty() || rows.get(0) == null ? "ENABLED" : rows.get(0);
        } catch (DataAccessException missingTable) {
            return "ENABLED";
        }
    }

    /** 运营查看计费账户：额度、实时未出账与可用额度一并返回，避免多处口径。 */
    public AccountView account(long tenantId) {
        return new AccountView(
                tenantId,
                balance(tenantId),
                creditLimit(tenantId),
                spendCap(tenantId),
                reservedCent(tenantId),
                unbilledCent(tenantId),
                availableCent(tenantId),
                accountStatus(tenantId));
    }

    /** 运营调整授信、消费上限与账户状态；全部走 upsert，不改余额与流水。 */
    @Transactional
    public void updateAccount(long tenantId, long creditLimitCent, long spendCapCent, String status) {
        if (creditLimitCent < 0 || spendCapCent < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "授信与消费上限不能为负数");
        }
        if (!"ENABLED".equals(status) && !"SUSPENDED".equals(status)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "账户状态只支持 ENABLED / SUSPENDED");
        }
        jdbc.update(
                "INSERT INTO billing_account (tenant_id, credit_limit_cent, spend_cap_cent, status) "
                        + "VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE credit_limit_cent = VALUES(credit_limit_cent), "
                        + "spend_cap_cent = VALUES(spend_cap_cent), status = VALUES(status)",
                tenantId,
                creditLimitCent,
                spendCapCent,
                status);
    }

    private long queryLong(String sql, long fallback, Object... args) {
        try {
            Long value = jdbc.queryForObject(sql, Long.class, args);
            return value == null ? fallback : value;
        } catch (DataAccessException missingTable) {
            return fallback;
        }
    }

    public long balance(long tenantId) {
        List<Long> rows = jdbc.query(
                "SELECT balance_after_cent FROM ledger_entry WHERE tenant_id = ? ORDER BY id DESC LIMIT 1",
                (rs, i) -> rs.getLong(1),
                tenantId);
        return rows.isEmpty() ? 0L : rows.get(0);
    }

    /** 余额变动前锁租户行：同一租户的充值/扣费串行，避免两边都按旧余额写流水。 */
    private void lockTenant(long tenantId) {
        jdbc.queryForObject("SELECT id FROM tenant WHERE id = ? FOR UPDATE", Long.class, tenantId);
    }

    public Page<LedgerView> ledger(long tenantId, int page, int size) {
        int p = Math.max(page, 1);
        int s = Math.min(Math.max(size, 1), 100);
        Long total = jdbc.queryForObject("SELECT COUNT(1) FROM ledger_entry WHERE tenant_id = ?", Long.class, tenantId);
        List<LedgerView> items = jdbc.query(
                "SELECT * FROM ledger_entry WHERE tenant_id = ? ORDER BY id DESC LIMIT ? OFFSET ?",
                LEDGER_MAPPER,
                tenantId,
                s,
                (p - 1) * s);
        return new Page<>(items, total == null ? 0 : total, p, s);
    }

    /** 导出用全量流水，按时间倒序；仅用于租户自助导出，调用方自行限制频率。 */
    public List<LedgerView> allLedger(long tenantId) {
        return jdbc.query("SELECT * FROM ledger_entry WHERE tenant_id = ? ORDER BY id DESC", LEDGER_MAPPER, tenantId);
    }

    /**
     * 余额入账。幂等键冲突时静默成功并返回 false，调用方据此判断「这次回调是重复的」。
     */
    @Transactional
    public boolean credit(
            long tenantId, long amountCent, String idempotencyKey, String refType, String refId, String remark) {
        if (amountCent <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "入账金额必须大于 0");
        }
        lockTenant(tenantId);
        Long exists = jdbc.queryForObject(
                "SELECT COUNT(1) FROM ledger_entry WHERE idempotency_key = ?", Long.class, idempotencyKey);
        if (exists != null && exists > 0) {
            return false;
        }
        long balance = balance(tenantId) + amountCent;
        jdbc.update(
                "INSERT INTO ledger_entry (tenant_id, type, amount_cent, balance_after_cent, ref_type, ref_id, "
                        + "idempotency_key, remark) VALUES (?, 'RECHARGE', ?, ?, ?, ?, ?, ?)",
                tenantId,
                amountCent,
                balance,
                refType,
                refId,
                idempotencyKey,
                remark);
        return true;
    }

    /**
     * 余额扣减。幂等键重复返回 false；余额不足抛 {@link ErrorCode#BIL_BALANCE_INSUFFICIENT}。
     *
     * <p>扣费只由账单支付与自动续订触发，不允许业务侧随便扣钱。</p>
     */
    @Transactional
    public boolean consume(
            long tenantId, long amountCent, String idempotencyKey, String refType, String refId, String remark) {
        if (amountCent <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "扣费金额必须大于 0");
        }
        lockTenant(tenantId);
        Long exists = jdbc.queryForObject(
                "SELECT COUNT(1) FROM ledger_entry WHERE idempotency_key = ?", Long.class, idempotencyKey);
        if (exists != null && exists > 0) {
            return false;
        }
        long balance = balance(tenantId);
        if (balance < amountCent) {
            throw new BizException(
                    ErrorCode.BIL_BALANCE_INSUFFICIENT, "余额不足，需 " + amountCent + " 分，当前 " + balance + " 分");
        }
        jdbc.update(
                "INSERT INTO ledger_entry (tenant_id, type, amount_cent, balance_after_cent, ref_type, ref_id, "
                        + "idempotency_key, remark) VALUES (?, 'CONSUME', ?, ?, ?, ?, ?, ?)",
                tenantId,
                -amountCent,
                balance - amountCent,
                refType,
                refId,
                idempotencyKey,
                remark);
        return true;
    }

    /** 订阅激活：写 subscription，同时把租户的套餐与配额字段对齐，避免两份数据打架。 */
    @Transactional
    public void activate(long tenantId, PlanView plan, int months) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime end = now.plusMonths(Math.max(months, 1));
        lockTenant(tenantId);
        jdbc.update(
                "UPDATE subscription SET status = 'EXPIRED', active_flag = NULL "
                        + "WHERE tenant_id = ? AND status IN ('TRIAL','ACTIVE','PAST_DUE')",
                tenantId);
        jdbc.update(
                "INSERT INTO subscription (tenant_id, plan_code, status, active_flag, start_at, end_at) "
                        + "VALUES (?, ?, 'ACTIVE', 1, ?, ?)",
                tenantId,
                plan.code(),
                Timestamp.valueOf(now),
                Timestamp.valueOf(end));
        jdbc.update(
                "UPDATE tenant SET plan_code = ?, max_qps = ?, max_faq = ?, expire_at = ? WHERE id = ?",
                plan.code(),
                plan.maxQps(),
                plan.maxFaq(),
                Timestamp.valueOf(end),
                tenantId);
    }

    /**
     * 降档到免费套餐：关掉试用/付费订阅，把租户套餐与配额换成免费档，并清空到期时间。
     *
     * <p>不清数据、不清余额；只改套餐边界，用户充值升级后原数据继续用。</p>
     */
    @Transactional
    public void downgradeToFree(long tenantId, PlanView free) {
        jdbc.update(
                "UPDATE subscription SET status = 'EXPIRED', active_flag = NULL "
                        + "WHERE tenant_id = ? AND status IN ('TRIAL','ACTIVE','PAST_DUE')",
                tenantId);
        jdbc.update(
                "UPDATE tenant SET plan_code = ?, max_qps = ?, max_faq = ?, expire_at = NULL WHERE id = ?",
                free.code(),
                free.maxQps(),
                free.maxFaq(),
                tenantId);
    }

    /** 开关自动续订；没有生效订阅时报错，避免用户以为开了实际没生效。 */
    public void setAutoRenew(long tenantId, boolean enabled) {
        int rows = jdbc.update(
                "UPDATE subscription SET auto_renew = ? WHERE tenant_id = ? "
                        + "AND status IN ('TRIAL','ACTIVE','PAST_DUE')",
                enabled,
                tenantId);
        if (rows == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "当前没有生效中的订阅");
        }
    }

    /**
     * 到期取消：只标记 cancel_at_period_end，不立即停服；到期后由订阅到期任务降档。
     * 恢复时清空标记与取消时间，订阅继续按原到期时间续费。
     */
    public void setCancelAtPeriodEnd(long tenantId, boolean cancel) {
        int rows = jdbc.update(
                "UPDATE subscription SET cancel_at_period_end = ?, canceled_at = ? "
                        + "WHERE tenant_id = ? AND status IN ('TRIAL','ACTIVE','PAST_DUE')",
                cancel,
                cancel ? Timestamp.valueOf(LocalDateTime.now()) : null,
                tenantId);
        if (rows == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "当前没有生效中的订阅");
        }
    }

    /**
     * 自动续订：余额足够时扣一个月月费并延长订阅。
     *
     * <p>幂等键带当前到期时间，同一周期重复跑不会扣两次；余额不足只记日志，等用户充值后下次再试。</p>
     *
     * @return 成功续订的租户数
     */
    public int autoRenewDue(int days, int limit) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM subscription WHERE deleted = 0 AND status = 'ACTIVE' AND auto_renew = 1 "
                        + "AND cancel_at_period_end = 0 "
                        + "AND end_at IS NOT NULL AND end_at <= ? ORDER BY end_at LIMIT ?",
                Long.class,
                Timestamp.valueOf(LocalDateTime.now().plusDays(Math.max(days, 1))),
                Math.min(Math.max(limit, 1), 200));
        int renewed = 0;
        for (Long id : ids) {
            try {
                if (renewSubscription(id)) {
                    renewed++;
                }
            } catch (RuntimeException e) {
                log.warn("订阅 {} 自动续订失败，留待下次重试：{}", id, e.getMessage());
            }
        }
        return renewed;
    }

    @Transactional
    public boolean renewSubscription(long subscriptionId) {
        List<RenewRow> rows = jdbc.query(
                "SELECT s.id, s.tenant_id, s.plan_code, s.end_at, p.price_cent, p.max_qps, p.max_faq "
                        + "FROM subscription s JOIN plan p ON p.code = s.plan_code AND p.deleted = 0 "
                        + "WHERE s.id = ? AND s.deleted = 0 AND s.status = 'ACTIVE' AND s.auto_renew = 1",
                (rs, i) -> new RenewRow(
                        rs.getLong("id"),
                        rs.getLong("tenant_id"),
                        rs.getString("plan_code"),
                        rs.getTimestamp("end_at").toLocalDateTime(),
                        rs.getLong("price_cent"),
                        rs.getInt("max_qps"),
                        rs.getInt("max_faq")),
                subscriptionId);
        if (rows.isEmpty()) {
            return false;
        }
        RenewRow row = rows.get(0);
        if (row.priceCent() <= 0) {
            return false;
        }
        lockTenant(row.tenantId());
        long balance = balance(row.tenantId());
        if (balance < row.priceCent()) {
            log.warn("租户 {} 自动续订余额不足：需 {} 分，当前 {} 分", row.tenantId(), row.priceCent(), balance);
            return false;
        }
        String key = "renew:" + row.id() + ":" + row.endAt();
        if (!consume(
                row.tenantId(),
                row.priceCent(),
                key,
                "SUBSCRIPTION",
                String.valueOf(row.id()),
                "自动续订 " + row.planCode())) {
            return false;
        }
        LocalDateTime base = row.endAt().isBefore(LocalDateTime.now()) ? LocalDateTime.now() : row.endAt();
        LocalDateTime newEnd = base.plusMonths(1);
        jdbc.update(
                "UPDATE subscription SET end_at = ?, cancel_at_period_end = 0, canceled_at = NULL WHERE id = ?",
                Timestamp.valueOf(newEnd),
                row.id());
        jdbc.update(
                "UPDATE tenant SET plan_code = ?, max_qps = ?, max_faq = ?, expire_at = ? WHERE id = ?",
                row.planCode(),
                row.maxQps(),
                row.maxFaq(),
                Timestamp.valueOf(newEnd),
                row.tenantId());
        log.info("租户 {} 自动续订完成：{} 延长至 {}", row.tenantId(), row.planCode(), newEnd);
        return true;
    }

    public Page<BillView> bills(long tenantId, int page, int size) {
        int p = Math.max(page, 1);
        int s = Math.min(Math.max(size, 1), 100);
        Long total = jdbc.queryForObject("SELECT COUNT(1) FROM bill WHERE tenant_id = ?", Long.class, tenantId);
        List<BillView> items = jdbc.query(
                "SELECT * FROM bill WHERE tenant_id = ? ORDER BY period DESC LIMIT ? OFFSET ?",
                BILL_MAPPER,
                tenantId,
                s,
                (p - 1) * s);
        return new Page<>(items, total == null ? 0 : total, p, s);
    }

    /** 导出用全量账单，按账期倒序。 */
    public List<BillView> allBills(long tenantId) {
        return jdbc.query("SELECT * FROM bill WHERE tenant_id = ? ORDER BY period DESC", BILL_MAPPER, tenantId);
    }

    /** 是否存在未结清账单：月结后未付、或只付了一部分。 */
    public boolean hasUnpaidBill(long tenantId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(1) FROM bill WHERE tenant_id = ? AND status IN ('ISSUED','PARTIAL')",
                Integer.class,
                tenantId);
        return count != null && count > 0;
    }

    /**
     * 用余额支付账单，支持部分支付。
     *
     * <p>先锁租户行再锁账单行：同一租户的余额变动串行，账单不会被并发扣两次。
     * 幂等键带上支付前已付金额，重复点击不会重复扣款。</p>
     */
    @Transactional
    public BillPaymentResult payBill(long tenantId, long billId) {
        return settleBill(tenantId, billId, true);
    }

    /**
     * @param required true 表示用户主动支付，余额不足要报错；false 表示月结自动扣款，扣不动就留 ISSUED
     */
    private BillPaymentResult settleBill(long tenantId, long billId, boolean required) {
        lockTenant(tenantId);
        List<BillSettlementRow> rows = jdbc.query(
                "SELECT amount_cent, paid_cent, status FROM bill WHERE id = ? AND tenant_id = ? FOR UPDATE",
                (rs, i) -> new BillSettlementRow(
                        rs.getLong("amount_cent"), rs.getLong("paid_cent"), rs.getString("status")),
                billId,
                tenantId);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "账单不存在");
        }
        BillSettlementRow bill = rows.get(0);
        long balance = balance(tenantId);
        if ("PAID".equals(bill.status()) || bill.paidCent() >= bill.amountCent()) {
            return new BillPaymentResult(billId, bill.amountCent(), bill.paidCent(), balance, "PAID", false);
        }
        if ("VOID".equals(bill.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "账单已作废");
        }
        long remaining = bill.amountCent() - bill.paidCent();
        long pay = Math.min(remaining, Math.max(balance, 0));
        if (pay <= 0) {
            if (required) {
                throw new BizException(
                        ErrorCode.BIL_BALANCE_INSUFFICIENT, "余额不足，需 " + remaining + " 分，当前 " + balance + " 分");
            }
            return new BillPaymentResult(billId, bill.amountCent(), bill.paidCent(), balance, bill.status(), false);
        }
        String key = "bill:" + billId + ":" + bill.paidCent();
        Integer exists =
                jdbc.queryForObject("SELECT COUNT(1) FROM ledger_entry WHERE idempotency_key = ?", Integer.class, key);
        if (exists == null || exists == 0) {
            jdbc.update(
                    "INSERT INTO ledger_entry (tenant_id, type, amount_cent, balance_after_cent, ref_type, ref_id, "
                            + "idempotency_key, remark) VALUES (?, 'CONSUME', ?, ?, 'BILL', ?, ?, ?)",
                    tenantId,
                    -pay,
                    balance - pay,
                    String.valueOf(billId),
                    key,
                    "支付账单 " + billId);
        }
        long paid = bill.paidCent() + pay;
        String status = paid >= bill.amountCent() ? "PAID" : "PARTIAL";
        jdbc.update(
                "UPDATE bill SET paid_cent = ?, status = ?, paid_at = CASE WHEN ? = 'PAID' THEN CURRENT_TIMESTAMP "
                        + "ELSE paid_at END WHERE id = ? AND tenant_id = ?",
                paid,
                status,
                status,
                billId,
                tenantId);
        return new BillPaymentResult(billId, bill.amountCent(), paid, balance - pay, status, "PAID".equals(status));
    }

    public List<BillItemView> billItems(long tenantId, long billId) {
        Integer cnt = jdbc.queryForObject(
                "SELECT COUNT(1) FROM bill WHERE id = ? AND tenant_id = ?", Integer.class, billId, tenantId);
        if (cnt == null || cnt == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "账单不存在");
        }
        return jdbc.query(
                "SELECT item_type, quantity, unit_price_cent, amount_cent FROM bill_item WHERE bill_id = ? ORDER BY id",
                (rs, i) -> new BillItemView(
                        rs.getString("item_type"),
                        rs.getLong("quantity"),
                        rs.getLong("unit_price_cent"),
                        rs.getLong("amount_cent")),
                billId);
    }

    /** 订单支付成功后置账单已付；账单是月结后生成的，通常晚于订单，允许 0 行。 */
    public void markBillPaid(long tenantId, Long billId) {
        if (billId == null) {
            return;
        }
        jdbc.update(
                "UPDATE bill SET status = 'PAID', paid_cent = amount_cent, paid_at = CURRENT_TIMESTAMP "
                        + "WHERE id = ? AND tenant_id = ? AND status <> 'PAID'",
                billId,
                tenantId);
    }

    /**
     * 在线支付账单入账：只核销账单剩余金额，超出部分退回余额。
     *
     * <p>账单可能在订单创建后被余额支付或另一笔在线订单结清，因此这里必须按结算时的剩余额重新计算，
     * 不能直接把账单置为全额已付，否则会吞掉重复支付的钱。</p>
     */
    @Transactional
    public void settleBillPayment(long tenantId, Long billId, long amountCent, String outTradeNo) {
        if (billId == null || amountCent <= 0) {
            return;
        }
        lockTenant(tenantId);
        List<BillSettlementRow> rows = jdbc.query(
                "SELECT amount_cent, paid_cent, status FROM bill WHERE id = ? AND tenant_id = ? FOR UPDATE",
                (rs, i) -> new BillSettlementRow(
                        rs.getLong("amount_cent"), rs.getLong("paid_cent"), rs.getString("status")),
                billId,
                tenantId);
        long applied = 0;
        if (!rows.isEmpty()) {
            BillSettlementRow bill = rows.get(0);
            if (!"PAID".equals(bill.status()) && !"VOID".equals(bill.status())) {
                long remaining = Math.max(0, bill.amountCent() - bill.paidCent());
                applied = Math.min(remaining, amountCent);
                if (applied > 0) {
                    long paid = bill.paidCent() + applied;
                    String status = paid >= bill.amountCent() ? "PAID" : "PARTIAL";
                    jdbc.update(
                            "UPDATE bill SET paid_cent = ?, status = ?, paid_at = CASE WHEN ? = 'PAID' "
                                    + "THEN CURRENT_TIMESTAMP ELSE paid_at END WHERE id = ? AND tenant_id = ?",
                            paid,
                            status,
                            status,
                            billId,
                            tenantId);
                }
            }
        }
        long overpaid = amountCent - applied;
        if (overpaid > 0) {
            credit(tenantId, overpaid, "bill-overpay:" + outTradeNo, "ORDER", outTradeNo, "账单重复或超额支付退回余额");
            log.warn("订单 {} 账单 {} 仅核销 {} 分，超付 {} 分已退回余额", outTradeNo, billId, applied, overpaid);
        }
    }

    /**
     * 余额退款：把已充值的余额原路退回，余额不足说明已被消费，拒绝退款。
     *
     * <p>幂等键由调用方按退款单号传入；同一笔退款重复执行不会重复扣余额。</p>
     */
    @Transactional
    public void refundBalance(long tenantId, long amountCent, String idempotencyKey, String outTradeNo, String reason) {
        if (amountCent <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "退款金额必须大于 0");
        }
        lockTenant(tenantId);
        long balance = balance(tenantId);
        if (balance < amountCent) {
            throw new BizException(
                    ErrorCode.BIL_BALANCE_INSUFFICIENT, "余额不足，无法退款：需 " + amountCent + " 分，当前 " + balance + " 分");
        }
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(1) FROM ledger_entry WHERE idempotency_key = ?", Integer.class, idempotencyKey);
        if (exists != null && exists > 0) {
            return;
        }
        jdbc.update(
                "INSERT INTO ledger_entry (tenant_id, type, amount_cent, balance_after_cent, ref_type, ref_id, "
                        + "idempotency_key, remark) VALUES (?, 'REFUND', ?, ?, 'ORDER', ?, ?, ?)",
                tenantId,
                -amountCent,
                balance - amountCent,
                outTradeNo,
                idempotencyKey,
                reason == null || reason.isBlank() ? "订单退款" : reason);
    }

    /**
     * 退款前预留余额：可退余额 = 账本余额 - 其他在途退款预留。
     * 预留记录同时进入 billing_reservation，后续消耗/退款判断都能看到这笔钱已被占用。
     */
    @Transactional
    public void reserveRefundBalance(long tenantId, long amountCent, String outRefundNo) {
        if (amountCent <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "退款金额必须大于 0");
        }
        lockTenant(tenantId);
        long balance = balance(tenantId);
        long reserved = reservedRefundCent(tenantId);
        long available = balance - reserved;
        if (available < amountCent) {
            throw new BizException(
                    ErrorCode.BIL_REFUND_CONFLICT,
                    "可退余额不足：需 " + amountCent + " 分，当前可退 " + Math.max(available, 0) + " 分");
        }
        jdbc.update(
                "INSERT INTO billing_reservation (tenant_id, trace_id, kind, reserved_cent, status, expires_at) "
                        + "VALUES (?, ?, 'REFUND', ?, 'RESERVED', ?)",
                tenantId,
                refundTraceId(outRefundNo),
                amountCent,
                Timestamp.valueOf(LocalDateTime.now().plusDays(7)));
    }

    /** 本地回退完成后核销退款预留；重复调用无副作用。 */
    @Transactional
    public void settleRefundReservation(long tenantId, String outRefundNo) {
        jdbc.update(
                "UPDATE billing_reservation SET status = 'SETTLED' "
                        + "WHERE tenant_id = ? AND trace_id = ? AND kind = 'REFUND' AND status = 'RESERVED'",
                tenantId,
                refundTraceId(outRefundNo));
    }

    /** 渠道失败或本地回退失败且确定不再退款时释放预留；只释放 RESERVED，避免重复释放。 */
    @Transactional
    public void releaseRefundReservation(long tenantId, String outRefundNo) {
        jdbc.update(
                "UPDATE billing_reservation SET status = 'RELEASED' "
                        + "WHERE tenant_id = ? AND trace_id = ? AND kind = 'REFUND' AND status = 'RESERVED'",
                tenantId,
                refundTraceId(outRefundNo));
    }

    /**
     * 账单退款预留：在 bill.refunding_cent 上占住本次退款金额，并写 bill_refund。
     * 可退已付 = paid_cent - 其他在途退款预留。
     */
    @Transactional
    public void reserveBillRefund(long tenantId, long billId, String outRefundNo, long amountCent) {
        if (amountCent <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "退款金额必须大于 0");
        }
        lockTenant(tenantId);
        List<BillMoneyRow> rows = jdbc.query(
                "SELECT amount_cent, paid_cent, refunding_cent, status FROM bill WHERE id = ? AND tenant_id = ? FOR UPDATE",
                (rs, i) -> new BillMoneyRow(
                        rs.getLong("amount_cent"),
                        rs.getLong("paid_cent"),
                        rs.getLong("refunding_cent"),
                        rs.getString("status")),
                billId,
                tenantId);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "账单不存在");
        }
        BillMoneyRow bill = rows.get(0);
        if ("VOID".equals(bill.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "账单已作废");
        }
        long available = bill.paidCent() - bill.refundingCent();
        if (available < amountCent) {
            throw new BizException(
                    ErrorCode.BIL_REFUND_CONFLICT,
                    "账单可退金额不足：需 " + amountCent + " 分，当前可退 " + Math.max(available, 0) + " 分");
        }
        jdbc.update(
                "INSERT INTO bill_refund (tenant_id, bill_id, out_refund_no, amount_cent, status) "
                        + "VALUES (?, ?, ?, ?, 'PENDING')",
                tenantId,
                billId,
                outRefundNo,
                amountCent);
        jdbc.update(
                "UPDATE bill SET refunding_cent = refunding_cent + ? WHERE id = ? AND tenant_id = ?",
                amountCent,
                billId,
                tenantId);
    }

    /** 渠道失败时释放账单预留；只处理 PENDING 的 bill_refund，重复调用无副作用。 */
    @Transactional
    public void releaseBillRefund(long tenantId, String outRefundNo) {
        List<BillRefundRow> rows = jdbc.query(
                "SELECT bill_id, amount_cent, status FROM bill_refund WHERE out_refund_no = ? AND tenant_id = ? FOR UPDATE",
                (rs, i) -> new BillRefundRow(rs.getLong("bill_id"), rs.getLong("amount_cent"), rs.getString("status")),
                outRefundNo,
                tenantId);
        if (rows.isEmpty()) {
            return;
        }
        BillRefundRow refund = rows.get(0);
        if (!"PENDING".equals(refund.status())) {
            return;
        }
        jdbc.update(
                "UPDATE bill_refund SET status = 'FAILED' WHERE out_refund_no = ? AND status = 'PENDING'", outRefundNo);
        jdbc.update(
                "UPDATE bill SET refunding_cent = GREATEST(refunding_cent - ?, 0) WHERE id = ? AND tenant_id = ?",
                refund.amountCent(),
                refund.billId(),
                tenantId);
    }

    /**
     * 账单退款本地回退：先释放本退款占用的 refunding_cent，再按账单当前已付回退。
     *
     * <p>bill_refund 是幂等凭据，已 APPLIED 直接返回原金额；退款金额超过可回退部分时，
     * 差额退回余额，与旧逻辑一致。</p>
     *
     * @return 实际回退到账单的金额
     */
    @Transactional
    public long applyBillRefund(long tenantId, long billId, String outRefundNo, long amountCent) {
        if (billId <= 0 || amountCent <= 0) {
            return 0;
        }
        lockTenant(tenantId);
        List<BillRefundRow> refundRows = jdbc.query(
                "SELECT bill_id, amount_cent, status FROM bill_refund WHERE out_refund_no = ? AND tenant_id = ? FOR UPDATE",
                (rs, i) -> new BillRefundRow(rs.getLong("bill_id"), rs.getLong("amount_cent"), rs.getString("status")),
                outRefundNo,
                tenantId);
        if (refundRows.isEmpty()) {
            // 历史数据可能缺失 bill_refund；先补 PENDING 再回退，保证本笔只执行一次。
            jdbc.update(
                    "INSERT INTO bill_refund (tenant_id, bill_id, out_refund_no, amount_cent, status) "
                            + "VALUES (?, ?, ?, ?, 'PENDING')",
                    tenantId,
                    billId,
                    outRefundNo,
                    amountCent);
            refundRows = jdbc.query(
                    "SELECT bill_id, amount_cent, status FROM bill_refund WHERE out_refund_no = ? AND tenant_id = ? FOR UPDATE",
                    (rs, i) ->
                            new BillRefundRow(rs.getLong("bill_id"), rs.getLong("amount_cent"), rs.getString("status")),
                    outRefundNo,
                    tenantId);
        }
        if (refundRows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "账单退款记录不存在");
        }
        BillRefundRow refund = refundRows.get(0);
        if ("APPLIED".equals(refund.status())) {
            return refund.amountCent();
        }
        if (!"PENDING".equals(refund.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "账单退款状态为 " + refund.status() + "，不能回退");
        }
        List<BillMoneyRow> rows = jdbc.query(
                "SELECT amount_cent, paid_cent, refunding_cent, status FROM bill WHERE id = ? AND tenant_id = ? FOR UPDATE",
                (rs, i) -> new BillMoneyRow(
                        rs.getLong("amount_cent"),
                        rs.getLong("paid_cent"),
                        rs.getLong("refunding_cent"),
                        rs.getString("status")),
                billId,
                tenantId);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "账单不存在");
        }
        BillMoneyRow bill = rows.get(0);
        long available = Math.max(0, bill.paidCent() - bill.refundingCent() + amountCent);
        long reversed = Math.min(Math.min(available, amountCent), Math.max(bill.paidCent(), 0));
        long paid = Math.max(0, bill.paidCent() - reversed);
        String status = paid <= 0 ? "ISSUED" : (paid >= bill.amountCent() ? "PAID" : "PARTIAL");
        jdbc.update(
                "UPDATE bill SET paid_cent = ?, refunding_cent = GREATEST(refunding_cent - ?, 0), status = ?, "
                        + "paid_at = CASE WHEN ? = 0 THEN NULL ELSE paid_at END WHERE id = ? AND tenant_id = ?",
                paid,
                amountCent,
                status,
                paid,
                billId,
                tenantId);
        jdbc.update(
                "UPDATE bill_refund SET status = 'APPLIED', applied_at = CURRENT_TIMESTAMP "
                        + "WHERE out_refund_no = ? AND status = 'PENDING'",
                outRefundNo);
        if (reversed < amountCent) {
            credit(
                    tenantId,
                    amountCent - reversed,
                    "refund-over:" + outRefundNo,
                    "ORDER",
                    outRefundNo,
                    "账单可退金额不足，差额退回余额");
        }
        return reversed;
    }

    private long reservedRefundCent(long tenantId) {
        Long reserved = jdbc.queryForObject(
                "SELECT COALESCE(SUM(reserved_cent), 0) FROM billing_reservation "
                        + "WHERE tenant_id = ? AND kind = 'REFUND' AND status = 'RESERVED'",
                Long.class,
                tenantId);
        return reserved == null ? 0L : reserved;
    }

    private static String refundTraceId(String outRefundNo) {
        return "refund:" + outRefundNo;
    }

    /**
     * 在线账单退款回退：按账单当前已付金额回退，不允许超过已付金额。
     *
     * @return 实际回退金额；账单在退款前已不是已付状态时返回 0
     */
    @Transactional
    public long reverseBillPayment(long tenantId, Long billId, long amountCent) {
        if (billId == null || amountCent <= 0) {
            return 0;
        }
        lockTenant(tenantId);
        List<BillSettlementRow> rows = jdbc.query(
                "SELECT amount_cent, paid_cent, status FROM bill WHERE id = ? AND tenant_id = ? FOR UPDATE",
                (rs, i) -> new BillSettlementRow(
                        rs.getLong("amount_cent"), rs.getLong("paid_cent"), rs.getString("status")),
                billId,
                tenantId);
        if (rows.isEmpty()) {
            return 0;
        }
        BillSettlementRow bill = rows.get(0);
        if ("VOID".equals(bill.status()) || bill.paidCent() <= 0) {
            return 0;
        }
        long reversed = Math.min(bill.paidCent(), amountCent);
        long paid = bill.paidCent() - reversed;
        String status = paid <= 0 ? "ISSUED" : "PARTIAL";
        jdbc.update(
                "UPDATE bill SET paid_cent = ?, status = ?, paid_at = CASE WHEN ? = 0 THEN NULL ELSE paid_at END "
                        + "WHERE id = ? AND tenant_id = ?",
                paid,
                status,
                paid,
                billId,
                tenantId);
        return reversed;
    }

    /**
     * 月结账单：按套餐模式把上月用量折成金额，写入 bill/bill_item。
     * 已存在的账单不覆盖（uk_bill_tenant_period），允许重复执行。
     *
     * @return 本次新生成的账单数
     */
    @Transactional
    public int generateBills(YearMonth period) {
        String p = period.toString();
        List<Long> tenantIds = billedTenantIds(period);
        int created = 0;
        for (Long tenantId : tenantIds) {
            PlanView plan = currentPlan(tenantId).orElse(null);
            // 免费档不出账：金额恒为 0，生成只会给账单列表添噪音
            if (plan == null || "FREE".equals(plan.code())) {
                continue;
            }
            UsageTotals totals =
                    usageTotals(tenantId, period.atDay(1), period.plusMonths(1).atDay(1));
            long calls = totals.calls();
            long tokens = billableTokens(totals, plan);
            List<BillItemView> items = new ArrayList<>();
            long amount = 0;
            if ("TIME".equals(plan.billingMode())) {
                // 月费已在订阅时预付，月结只结算超额，不能再把 SUBSCRIPTION 计一次应收
                long overCalls = Math.max(calls - plan.includedCalls(), 0);
                long overTokens = Math.max(tokens - plan.includedTokens(), 0);
                if (overCalls > 0) {
                    long cent = ceilDiv(overCalls, 1000) * plan.overageCallsCent();
                    items.add(new BillItemView("OVERAGE_CALLS", overCalls, plan.overageCallsCent(), cent));
                    amount += cent;
                }
                if (overTokens > 0) {
                    long cent = ceilDiv(overTokens, TOKENS_PER_UNIT) * plan.overageTokensCent();
                    items.add(new BillItemView("OVERAGE_TOKENS", overTokens, plan.overageTokensCent(), cent));
                    amount += cent;
                }
            } else {
                long callCent = ceilDiv(calls, 1000) * plan.overageCallsCent();
                long tokenCent = ceilDiv(tokens, TOKENS_PER_UNIT) * plan.overageTokensCent();
                items.add(new BillItemView("CALLS", calls, plan.overageCallsCent(), callCent));
                items.add(new BillItemView("TOKENS", tokens, plan.overageTokensCent(), tokenCent));
                amount = callCent + tokenCent;
            }
            if (amount <= 0) {
                continue;
            }
            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(1) FROM bill WHERE tenant_id = ? AND period = ?", Integer.class, tenantId, p);
            if (exists != null && exists > 0) {
                continue;
            }
            jdbc.update(
                    "INSERT INTO bill (tenant_id, period, billing_mode, calls, tokens, amount_cent, status, issued_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, 'ISSUED', CURRENT_TIMESTAMP)",
                    tenantId,
                    p,
                    plan.billingMode(),
                    calls,
                    tokens,
                    amount);
            Long billId = jdbc.queryForObject(
                    "SELECT id FROM bill WHERE tenant_id = ? AND period = ?", Long.class, tenantId, p);
            for (BillItemView item : items) {
                jdbc.update(
                        "INSERT INTO bill_item (bill_id, item_type, quantity, unit_price_cent, amount_cent) VALUES (?, ?, ?, ?, ?)",
                        billId,
                        item.itemType(),
                        item.quantity(),
                        item.unitPriceCent(),
                        item.amountCent());
            }
            // 月结生成后立即尝试从余额扣款；余额不足保留 ISSUED，等用户主动支付
            settleBill(tenantId, billId, false);
            created++;
        }
        return created;
    }

    private static long ceilDiv(long value, long unit) {
        return value <= 0 ? 0 : (value + unit - 1) / unit;
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    /**
     * @param plan           当前套餐，可能为空（未开通）
     * @param usedCalls      本周期的调用次数
     * @param usedTokens     计费口径 token：平台保底 1 份、稳定档按倍率折算，自有模型不计入
     * @param platformTokens 平台保底档原始 token，仅用于展示
     * @param stableTokens   平台稳定档原始 token，仅用于展示
     * @param customTokens   自有模型原始 token，只统计不计费
     * @param modelTier      租户当前模型档位
     */
    public record CycleUsage(
            PlanView plan,
            long usedCalls,
            long usedTokens,
            long platformTokens,
            long stableTokens,
            long customTokens,
            String modelTier,
            Instant startAt,
            Instant endAt) {

        public boolean callsExceeded() {
            return plan != null && plan.includedCalls() > 0 && usedCalls >= plan.includedCalls();
        }

        public boolean tokensExceeded() {
            return plan != null && plan.includedTokens() > 0 && usedTokens >= plan.includedTokens();
        }
    }

    /** 计量口径的原始分桶；{@code billableTokens} 由套餐倍率决定，不在这里算。 */
    private record UsageTotals(long calls, long platformTokens, long stableTokens, long customTokens) {

        private static final UsageTotals EMPTY = new UsageTotals(0, 0, 0, 0);

        /** 旧口径只有一桶 token，按平台保底计。 */
        private static UsageTotals allBillable(long calls, long tokens) {
            return new UsageTotals(calls, tokens, 0, 0);
        }
    }

    public record PlanView(
            String code,
            String name,
            String billingMode,
            long priceCent,
            String period,
            long includedCalls,
            long includedTokens,
            long overageCallsCent,
            long overageTokensCent,
            int maxQps,
            int maxFaq,
            boolean allowCustomModel,
            int trialDays,
            boolean allowStableModel,
            int stableTokenMultiplier) {}

    public record AccountView(
            long tenantId,
            long balanceCent,
            long creditLimitCent,
            long spendCapCent,
            long reservedCent,
            long unbilledCent,
            long availableCent,
            String status) {}

    public record SubscriptionView(
            String planCode,
            String status,
            Instant startAt,
            Instant endAt,
            boolean autoRenew,
            boolean cancelAtPeriodEnd,
            Instant canceledAt) {}

    public record BillView(
            long id,
            String period,
            String billingMode,
            long calls,
            long tokens,
            long amountCent,
            long paidCent,
            String status,
            Instant issuedAt,
            Instant paidAt) {}

    public record BillItemView(String itemType, long quantity, long unitPriceCent, long amountCent) {}

    private record BillSettlementRow(long amountCent, long paidCent, String status) {}

    private record BillMoneyRow(long amountCent, long paidCent, long refundingCent, String status) {}

    private record BillRefundRow(long billId, long amountCent, String status) {}

    private record RenewRow(
            long id, long tenantId, String planCode, LocalDateTime endAt, long priceCent, int maxQps, int maxFaq) {}

    /**
     * @param balanceCent 支付后余额
     * @param paidNow     本次是否完成支付（部分支付时为 false）
     */
    public record BillPaymentResult(
            long billId, long amountCent, long paidCent, long balanceCent, String status, boolean paidNow) {}

    public record LedgerView(
            long id,
            String type,
            long amountCent,
            long balanceAfterCent,
            String refType,
            String refId,
            String remark,
            Instant createdAt) {}

    public record Page<T>(List<T> items, long total, int page, int size) {}
}
