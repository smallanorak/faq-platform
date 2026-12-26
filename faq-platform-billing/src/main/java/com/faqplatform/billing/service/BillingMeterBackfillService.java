package com.faqplatform.billing.service;

import com.faqplatform.core.billing.UsageMeterPort;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 计量切换回填：V28 后账单改读 {@code billing_meter_daily}，但部署前只有 {@code qa_stat_daily}。
 *
 * <p>切换日之前按日统计回填；切换日当天只能用 {@code qa_call_log} 明细中切换时点之前的部分，
 * 避免和切换后已经写入的新计量重复。回填事件使用确定性 traceId，重复执行不会重复计费。</p>
 */
public class BillingMeterBackfillService {

    private static final int MAX_RANGE_DAYS = 366;

    private final JdbcTemplate jdbc;
    private final BillingMeterService meter;
    private final LocalDateTime cutoverAt;

    public BillingMeterBackfillService(JdbcTemplate jdbc, BillingMeterService meter, LocalDateTime cutoverAt) {
        this.jdbc = jdbc;
        this.meter = meter;
        this.cutoverAt = cutoverAt == null ? LocalDate.now().atStartOfDay() : cutoverAt;
    }

    public BackfillSummary rebuild(LocalDate from, LocalDate to, boolean dryRun) {
        validate(from, to);
        LocalDate cutoverDate = cutoverAt.toLocalDate();
        LocalDate effectiveTo = to.isAfter(cutoverDate) ? cutoverDate : to;
        List<Long> tenants = jdbc.queryForList("SELECT id FROM tenant WHERE deleted = 0 ORDER BY id", Long.class);
        long calls = 0;
        long promptTokens = 0;
        long completionTokens = 0;
        int tenantDays = 0;
        if (!from.isAfter(effectiveTo)) {
            for (LocalDate date = from; !date.isAfter(effectiveTo); date = date.plusDays(1)) {
                String source = date.isBefore(cutoverDate) ? "STAT" : "DETAIL";
                for (Long tenantId : tenants) {
                    if (alreadyApplied(tenantId, date, source)) {
                        continue;
                    }
                    // 该租户当天已经有真实计量事件：再回填会把同一批用量算两遍，直接跳过
                    if (meterHasEvents(tenantId, date)) {
                        continue;
                    }
                    Usage usage = date.isBefore(cutoverDate) ? statUsage(tenantId, date) : detailUsage(tenantId, date);
                    tenantDays++;
                    calls += usage.calls();
                    promptTokens += usage.promptTokens();
                    completionTokens += usage.completionTokens();
                    if (!dryRun) {
                        apply(tenantId, date, source, usage);
                    }
                }
            }
        }
        return new BackfillSummary(from, to, cutoverAt, dryRun, tenantDays, calls, promptTokens, completionTokens);
    }

    public CoverageReport coverage(LocalDate from, LocalDate to) {
        validate(from, to);
        LocalDate cutoverDate = cutoverAt.toLocalDate();
        LocalDate effectiveTo = to.isAfter(cutoverDate) ? cutoverDate : to;
        List<Long> tenants = jdbc.queryForList("SELECT id FROM tenant WHERE deleted = 0 ORDER BY id", Long.class);
        List<CoverageRow> rows = new ArrayList<>();
        if (from.isAfter(effectiveTo)) {
            return new CoverageReport(from, to, cutoverAt, rows);
        }
        for (Long tenantId : tenants) {
            long expectedCalls = 0;
            long expectedPrompt = 0;
            long expectedCompletion = 0;
            for (LocalDate date = from; !date.isAfter(effectiveTo); date = date.plusDays(1)) {
                Usage expected = date.isBefore(cutoverDate) ? statUsage(tenantId, date) : detailUsage(tenantId, date);
                expectedCalls += expected.calls();
                expectedPrompt += expected.promptTokens();
                expectedCompletion += expected.completionTokens();
            }
            Meter meter = meterUsage(tenantId, from, effectiveTo);
            rows.add(new CoverageRow(
                    tenantId,
                    meter.calls(),
                    expectedCalls,
                    meter.promptTokens(),
                    expectedPrompt,
                    meter.completionTokens(),
                    expectedCompletion));
        }
        return new CoverageReport(from, to, cutoverAt, rows);
    }

    private void apply(long tenantId, LocalDate date, String source, Usage usage) {
        if (usage.calls() > 0 || usage.promptTokens() > 0 || usage.completionTokens() > 0) {
            meter.recordAt(
                    new UsageMeterPort.UsageEvent(
                            tenantId,
                            "bf:" + date + ":" + tenantId + ":" + source,
                            usage.calls(),
                            usage.promptTokens(),
                            usage.completionTokens(),
                            "BACKFILL"),
                    date);
        }
        jdbc.update(
                "INSERT INTO billing_meter_backfill "
                        + "(tenant_id, stat_date, source, cutoff_at, checksum) VALUES (?, ?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE checksum = VALUES(checksum)",
                tenantId,
                Date.valueOf(date),
                source,
                Timestamp.valueOf(cutoverAt),
                usage.checksum());
    }

    private boolean alreadyApplied(long tenantId, LocalDate date, String source) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(1) FROM billing_meter_backfill " + "WHERE tenant_id = ? AND stat_date = ? AND source = ?",
                Integer.class,
                tenantId,
                Date.valueOf(date),
                source);
        return count != null && count > 0;
    }

    /** 该租户当天是否已有真实计量事件（运行期写入或此前回填）；有就说明计量不缺，回填只会重复。 */
    private boolean meterHasEvents(long tenantId, LocalDate date) {
        try {
            Integer count = jdbc.queryForObject(
                    "SELECT COUNT(1) FROM billing_meter_event WHERE tenant_id = ? AND stat_date = ?",
                    Integer.class,
                    tenantId,
                    Date.valueOf(date));
            return count != null && count > 0;
        } catch (DataAccessException missingTable) {
            return false;
        }
    }

    private Usage statUsage(long tenantId, LocalDate date) {
        try {
            return jdbc.queryForObject(
                    "SELECT billable_calls, prompt_tokens, completion_tokens FROM qa_stat_daily "
                            + "WHERE tenant_id = ? AND stat_date = ?",
                    (rs, rowNum) -> new Usage(
                            Math.max(0L, rs.getLong("billable_calls")),
                            Math.max(0L, rs.getLong("prompt_tokens")),
                            Math.max(0L, rs.getLong("completion_tokens"))),
                    tenantId,
                    Date.valueOf(date));
        } catch (org.springframework.dao.EmptyResultDataAccessException missing) {
            return Usage.EMPTY;
        }
    }

    private Usage detailUsage(long tenantId, LocalDate date) {
        LocalDateTime start = date.atStartOfDay();
        try {
            return jdbc.queryForObject(
                    "SELECT COALESCE(SUM(CASE WHEN source = 'REJECTED' THEN 0 ELSE 1 END), 0) AS calls, "
                            + "COALESCE(SUM(CASE WHEN source = 'REJECTED' THEN 0 ELSE prompt_tokens END), 0) AS prompt_tokens, "
                            + "COALESCE(SUM(CASE WHEN source = 'REJECTED' THEN 0 ELSE completion_tokens END), 0) AS completion_tokens "
                            + "FROM qa_call_log WHERE tenant_id = ? AND created_at >= ? AND created_at < ?",
                    (rs, rowNum) -> new Usage(
                            Math.max(0L, rs.getLong("calls")),
                            Math.max(0L, rs.getLong("prompt_tokens")),
                            Math.max(0L, rs.getLong("completion_tokens"))),
                    tenantId,
                    Timestamp.valueOf(start),
                    Timestamp.valueOf(cutoverAt));
        } catch (DataAccessException missingDetailTable) {
            return Usage.EMPTY;
        }
    }

    private Meter meterUsage(long tenantId, LocalDate from, LocalDate to) {
        try {
            return jdbc.queryForObject(
                    "SELECT COALESCE(SUM(calls), 0) AS calls, "
                            + "COALESCE(SUM(prompt_tokens), 0) AS prompt_tokens, "
                            + "COALESCE(SUM(completion_tokens), 0) AS completion_tokens "
                            + "FROM billing_meter_daily WHERE tenant_id = ? AND stat_date BETWEEN ? AND ?",
                    (rs, rowNum) -> new Meter(
                            rs.getLong("calls"), rs.getLong("prompt_tokens"), rs.getLong("completion_tokens")),
                    tenantId,
                    Date.valueOf(from),
                    Date.valueOf(to));
        } catch (DataAccessException missingMeterTable) {
            return Meter.EMPTY;
        }
    }

    private static void validate(LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "回填日期范围不合法");
        }
        if (ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) {
            throw new BizException(ErrorCode.PARAM_INVALID, "单次回填不能超过 " + MAX_RANGE_DAYS + " 天");
        }
    }

    private record Usage(long calls, long promptTokens, long completionTokens) {
        private static final Usage EMPTY = new Usage(0, 0, 0);

        private String checksum() {
            return calls + ":" + promptTokens + ":" + completionTokens;
        }
    }

    private record Meter(long calls, long promptTokens, long completionTokens) {
        private static final Meter EMPTY = new Meter(0, 0, 0);
    }

    public record BackfillSummary(
            LocalDate from,
            LocalDate to,
            LocalDateTime cutoverAt,
            boolean dryRun,
            int tenantDays,
            long calls,
            long promptTokens,
            long completionTokens) {}

    public record CoverageRow(
            long tenantId,
            long meterCalls,
            long expectedCalls,
            long meterPromptTokens,
            long expectedPromptTokens,
            long meterCompletionTokens,
            long expectedCompletionTokens) {}

    public record CoverageReport(LocalDate from, LocalDate to, LocalDateTime cutoverAt, List<CoverageRow> rows) {}
}
