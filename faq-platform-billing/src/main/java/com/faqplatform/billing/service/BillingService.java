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
            rs.getInt("trial_days"));

    private static final RowMapper<SubscriptionView> SUB_MAPPER = (rs, i) -> new SubscriptionView(
            rs.getString("plan_code"),
            rs.getString("status"),
            toInstant(rs.getTimestamp("start_at")),
            toInstant(rs.getTimestamp("end_at")),
            rs.getBoolean("auto_renew"));

    private static final RowMapper<BillView> BILL_MAPPER = (rs, i) -> new BillView(
            rs.getLong("id"),
            rs.getString("period"),
            rs.getString("billing_mode"),
            rs.getLong("calls"),
            rs.getLong("tokens"),
            rs.getLong("amount_cent"),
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
        List<PlanView> rows =
                jdbc.query("SELECT * FROM plan WHERE code = ? AND deleted = 0", PLAN_MAPPER, code.trim());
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
        List<long[]> rows = jdbc.query(
                "SELECT COALESCE(SUM(billable_calls),0), COALESCE(SUM(prompt_tokens + completion_tokens),0) "
                        + "FROM qa_stat_daily WHERE tenant_id = ? AND stat_date >= ? AND stat_date < ?",
                (rs, i) -> new long[] {rs.getLong(1), rs.getLong(2)},
                tenantId,
                Date.valueOf(start.toLocalDate()),
                Date.valueOf(end.toLocalDate()));
        long[] used = rows.isEmpty() ? new long[] {0, 0} : rows.get(0);
        return new CycleUsage(plan, used[0], used[1], start.toInstant(java.time.ZoneOffset.UTC), end.toInstant(java.time.ZoneOffset.UTC));
    }

    public long balance(long tenantId) {
        List<Long> rows = jdbc.query(
                "SELECT balance_after_cent FROM ledger_entry WHERE tenant_id = ? ORDER BY id DESC LIMIT 1",
                (rs, i) -> rs.getLong(1),
                tenantId);
        return rows.isEmpty() ? 0L : rows.get(0);
    }

    public Page<LedgerView> ledger(long tenantId, int page, int size) {
        int p = Math.max(page, 1);
        int s = Math.min(Math.max(size, 1), 100);
        Long total = jdbc.queryForObject(
                "SELECT COUNT(1) FROM ledger_entry WHERE tenant_id = ?", Long.class, tenantId);
        List<LedgerView> items = jdbc.query(
                "SELECT * FROM ledger_entry WHERE tenant_id = ? ORDER BY id DESC LIMIT ? OFFSET ?",
                LEDGER_MAPPER,
                tenantId,
                s,
                (p - 1) * s);
        return new Page<>(items, total == null ? 0 : total, p, s);
    }

    /**
     * 余额入账。幂等键冲突时静默成功并返回 false，调用方据此判断「这次回调是重复的」。
     */
    @Transactional
    public boolean credit(long tenantId, long amountCent, String idempotencyKey, String refType, String refId, String remark) {
        if (amountCent <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "入账金额必须大于 0");
        }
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

    /** 订阅激活：写 subscription，同时把租户的套餐与配额字段对齐，避免两份数据打架。 */
    @Transactional
    public void activate(long tenantId, PlanView plan, int months) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime end = now.plusMonths(Math.max(months, 1));
        jdbc.update("UPDATE subscription SET status = 'EXPIRED' WHERE tenant_id = ? AND status IN ('TRIAL','ACTIVE')", tenantId);
        jdbc.update(
                "INSERT INTO subscription (tenant_id, plan_code, status, start_at, end_at) VALUES (?, ?, 'ACTIVE', ?, ?)",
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
                "UPDATE subscription SET status = 'EXPIRED' WHERE tenant_id = ? AND status IN ('TRIAL','ACTIVE')",
                tenantId);
        jdbc.update(
                "UPDATE tenant SET plan_code = ?, max_qps = ?, max_faq = ?, expire_at = NULL WHERE id = ?",
                free.code(),
                free.maxQps(),
                free.maxFaq(),
                tenantId);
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
                "UPDATE bill SET status = 'PAID', paid_at = CURRENT_TIMESTAMP "
                        + "WHERE id = ? AND tenant_id = ? AND status <> 'PAID'",
                billId,
                tenantId);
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
        List<Long> tenantIds = jdbc.queryForList(
                "SELECT DISTINCT tenant_id FROM qa_stat_daily WHERE stat_date >= ? AND stat_date < ?",
                Long.class,
                Date.valueOf(period.atDay(1)),
                Date.valueOf(period.plusMonths(1).atDay(1)));
        int created = 0;
        for (Long tenantId : tenantIds) {
            PlanView plan = currentPlan(tenantId).orElse(null);
            // 免费档不出账：金额恒为 0，生成只会给账单列表添噪音
            if (plan == null || "FREE".equals(plan.code())) {
                continue;
            }
            long[] used = jdbc.query(
                    "SELECT COALESCE(SUM(billable_calls),0), COALESCE(SUM(prompt_tokens + completion_tokens),0) "
                            + "FROM qa_stat_daily WHERE tenant_id = ? AND stat_date >= ? AND stat_date < ?",
                    (rs, i) -> new long[] {rs.getLong(1), rs.getLong(2)},
                    tenantId,
                    Date.valueOf(period.atDay(1)),
                    Date.valueOf(period.plusMonths(1).atDay(1))).get(0);
            long calls = used[0];
            long tokens = used[1];
            List<BillItemView> items = new ArrayList<>();
            long amount = 0;
            if ("TIME".equals(plan.billingMode())) {
                long overCalls = Math.max(calls - plan.includedCalls(), 0);
                long overTokens = Math.max(tokens - plan.includedTokens(), 0);
                items.add(new BillItemView("SUBSCRIPTION", 1, plan.priceCent(), plan.priceCent()));
                amount += plan.priceCent();
                if (overCalls > 0) {
                    long cent = ceilDiv(overCalls, 1000) * plan.overageCallsCent();
                    items.add(new BillItemView("OVERAGE_CALLS", overCalls, plan.overageCallsCent(), cent));
                    amount += cent;
                }
                if (overTokens > 0) {
                    long cent = ceilDiv(overTokens, 1000) * plan.overageTokensCent();
                    items.add(new BillItemView("OVERAGE_TOKENS", overTokens, plan.overageTokensCent(), cent));
                    amount += cent;
                }
            } else {
                long callCent = ceilDiv(calls, 1000) * plan.overageCallsCent();
                long tokenCent = ceilDiv(tokens, 1000) * plan.overageTokensCent();
                items.add(new BillItemView("CALLS", calls, plan.overageCallsCent(), callCent));
                items.add(new BillItemView("TOKENS", tokens, plan.overageTokensCent(), tokenCent));
                amount = callCent + tokenCent;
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
     * @param plan  当前套餐，可能为空（未开通）
     * @param quotaExceeded 是否已达套餐包含额度（仅 TIME 有意义）
     */
    public record CycleUsage(PlanView plan, long usedCalls, long usedTokens, Instant startAt, Instant endAt) {

        public boolean callsExceeded() {
            return plan != null && plan.includedCalls() > 0 && usedCalls >= plan.includedCalls();
        }

        public boolean tokensExceeded() {
            return plan != null && plan.includedTokens() > 0 && usedTokens >= plan.includedTokens();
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
            int trialDays) {}

    public record SubscriptionView(String planCode, String status, Instant startAt, Instant endAt, boolean autoRenew) {}

    public record BillView(
            long id,
            String period,
            String billingMode,
            long calls,
            long tokens,
            long amountCent,
            String status,
            Instant issuedAt,
            Instant paidAt) {}

    public record BillItemView(String itemType, long quantity, long unitPriceCent, long amountCent) {}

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
