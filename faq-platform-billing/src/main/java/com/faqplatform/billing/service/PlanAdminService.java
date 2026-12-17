package com.faqplatform.billing.service;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.annotation.Transactional;

/**
 * 平台运营维护套餐规则。
 *
 * <p>规则是运营参数，不是代码常量：FREE 次数、TIME 月费与超额单价、QPS/FAQ 上限都要能在后台改。
 * 套餐编码是订阅与账单的外键语义，创建后不可改；停用用 status，不提供物理删除。</p>
 */
public class PlanAdminService {

    private static final RowMapper<PlanAdminView> MAPPER = (rs, i) -> new PlanAdminView(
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
            rs.getString("status"),
            rs.getInt("sort_no"),
            rs.getTimestamp("created_at") == null
                    ? null
                    : rs.getTimestamp("created_at").toInstant(),
            rs.getBoolean("allow_stable_model"),
            rs.getInt("stable_token_multiplier"));

    private final JdbcTemplate jdbc;

    public PlanAdminService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<PlanAdminView> list() {
        return jdbc.query("SELECT * FROM plan WHERE deleted = 0 ORDER BY sort_no, id", MAPPER);
    }

    @Transactional
    public PlanAdminView create(PlanRequest request) {
        Validated v = validate(request);
        Integer exists = jdbc.queryForObject("SELECT COUNT(1) FROM plan WHERE code = ?", Integer.class, v.code());
        if (exists != null && exists > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "套餐编码已存在：" + v.code());
        }
        jdbc.update(
                "INSERT INTO plan (code, name, billing_mode, price_cent, period, included_calls, included_tokens, "
                        + "overage_calls_cent, overage_tokens_cent, max_qps, max_faq, allow_custom_model, trial_days, "
                        + "status, sort_no, allow_stable_model, stable_token_multiplier) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                v.code(),
                v.name(),
                v.billingMode(),
                v.priceCent(),
                v.period(),
                v.includedCalls(),
                v.includedTokens(),
                v.overageCallsCent(),
                v.overageTokensCent(),
                v.maxQps(),
                v.maxFaq(),
                v.allowCustomModel(),
                v.trialDays(),
                v.status(),
                v.sortNo(),
                v.allowStableModel(),
                v.stableTokenMultiplier());
        return find(v.code());
    }

    @Transactional
    public PlanAdminView update(String code, PlanRequest request) {
        PlanAdminView existing = find(code);
        PlanRequest normalized = new PlanRequest(
                existing.code(),
                request.name(),
                request.billingMode(),
                request.priceCent(),
                request.period(),
                request.includedCalls(),
                request.includedTokens(),
                request.overageCallsCent(),
                request.overageTokensCent(),
                request.maxQps(),
                request.maxFaq(),
                request.allowCustomModel(),
                request.trialDays(),
                request.status(),
                request.sortNo(),
                request.allowStableModel(),
                request.stableTokenMultiplier());
        Validated v = validate(normalized);
        jdbc.update(
                "UPDATE plan SET name = ?, billing_mode = ?, price_cent = ?, period = ?, included_calls = ?, "
                        + "included_tokens = ?, overage_calls_cent = ?, overage_tokens_cent = ?, max_qps = ?, max_faq = ?, "
                        + "allow_custom_model = ?, trial_days = ?, status = ?, sort_no = ?, allow_stable_model = ?, "
                        + "stable_token_multiplier = ? WHERE code = ? AND deleted = 0",
                v.name(),
                v.billingMode(),
                v.priceCent(),
                v.period(),
                v.includedCalls(),
                v.includedTokens(),
                v.overageCallsCent(),
                v.overageTokensCent(),
                v.maxQps(),
                v.maxFaq(),
                v.allowCustomModel(),
                v.trialDays(),
                v.status(),
                v.sortNo(),
                v.allowStableModel(),
                v.stableTokenMultiplier(),
                v.code());
        // 存量租户的 QPS/FAQ 上限跟套餐走，最多 60 秒缓存后生效
        jdbc.update(
                "UPDATE tenant SET max_qps = ?, max_faq = ? WHERE plan_code = ? AND deleted = 0",
                v.maxQps(),
                v.maxFaq(),
                v.code());
        return find(v.code());
    }

    private PlanAdminView find(String code) {
        List<PlanAdminView> rows = jdbc.query("SELECT * FROM plan WHERE code = ? AND deleted = 0", MAPPER, code);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "套餐不存在：" + code);
        }
        return rows.get(0);
    }

    private Validated validate(PlanRequest r) {
        String code = r.code() == null ? "" : r.code().trim().toUpperCase();
        if (code.isEmpty() || code.length() > 32) {
            throw new BizException(ErrorCode.PARAM_INVALID, "套餐编码必填且不超过 32 字符");
        }
        String name = r.name() == null ? "" : r.name().trim();
        if (name.isEmpty() || name.length() > 64) {
            throw new BizException(ErrorCode.PARAM_INVALID, "套餐名称必填且不超过 64 字符");
        }
        String mode = r.billingMode() == null ? "" : r.billingMode().trim().toUpperCase();
        if (!"TIME".equals(mode) && !"TRAFFIC".equals(mode)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "计费模式只能是 TIME 或 TRAFFIC");
        }
        String period = r.period() == null || r.period().isBlank()
                ? null
                : r.period().trim().toUpperCase();
        if ("TIME".equals(mode)) {
            if (period == null) {
                period = "MONTH";
            }
            if (!"MONTH".equals(period) && !"YEAR".equals(period)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "TIME 套餐周期只能是 MONTH 或 YEAR");
            }
        } else {
            period = null;
        }
        String status = r.status() == null || r.status().isBlank()
                ? "ENABLED"
                : r.status().trim().toUpperCase();
        if (!"ENABLED".equals(status) && !"DISABLED".equals(status)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "状态只能是 ENABLED 或 DISABLED");
        }
        long price = nonNegative(r.priceCent(), "套餐价格");
        long includedCalls = nonNegative(r.includedCalls(), "包含调用数");
        long includedTokens = nonNegative(r.includedTokens(), "包含 token 数");
        long overageCalls = nonNegative(r.overageCallsCent(), "超额调用单价");
        long overageTokens = nonNegative(r.overageTokensCent(), "超额 token 单价");
        int maxQps = positive(r.maxQps(), "QPS 上限");
        int maxFaq = positive(r.maxFaq(), "FAQ 上限");
        int trialDays = (int) Math.min(nonNegative(r.trialDays(), "试用天数"), 365);
        int sortNo = r.sortNo();
        int multiplier = (int) Math.min(nonNegative(r.stableTokenMultiplier(), "稳定档倍率"), 1000);
        if (multiplier < 100) {
            multiplier = 100;
        }
        return new Validated(
                code,
                name,
                mode,
                price,
                period,
                includedCalls,
                includedTokens,
                overageCalls,
                overageTokens,
                maxQps,
                maxFaq,
                r.allowCustomModel(),
                trialDays,
                status,
                sortNo,
                r.allowStableModel(),
                multiplier);
    }

    private static long nonNegative(long value, String label) {
        if (value < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, label + "不能为负数");
        }
        return value;
    }

    private static int positive(int value, String label) {
        if (value <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, label + "必须大于 0");
        }
        return value;
    }

    /**
     * @param code             套餐编码，创建后不可修改
     * @param billingMode      TIME 周期订阅 / TRAFFIC 按量付费
     * @param priceCent        TIME 月费（分）；TRAFFIC 填 0
     * @param period           TIME 的 MONTH/YEAR；TRAFFIC 忽略
     * @param includedCalls    周期内包含调用数，0 表示不限
     * @param includedTokens   周期内包含 token 数，0 表示不限
     * @param overageCallsCent 每 1000 次超额单价（分）
     * @param overageTokensCent 每 100 万 token 超额单价（分）
     * @param maxQps           QPS 上限
     * @param maxFaq           FAQ 条数上限
     * @param allowCustomModel 是否允许自有模型
     * @param trialDays        试用天数，0 表示不试用
     * @param status           ENABLED/DISABLED
     * @param sortNo           展示排序
     * @param allowStableModel 是否开放平台稳定档模型
     * @param stableTokenMultiplier 稳定档 token 计价倍率（百分数，200 = 2 倍）
     */
    public record PlanRequest(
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
            String status,
            int sortNo,
            boolean allowStableModel,
            int stableTokenMultiplier) {}

    public record PlanAdminView(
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
            String status,
            int sortNo,
            Instant createdAt,
            boolean allowStableModel,
            int stableTokenMultiplier) {}

    private record Validated(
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
            String status,
            int sortNo,
            boolean allowStableModel,
            int stableTokenMultiplier) {}
}
