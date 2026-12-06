package com.faqplatform.core.context;

import com.faqplatform.core.id.SnowflakeIds;
import org.slf4j.MDC;

/**
 * 链路标识的口径与工具。
 *
 * <p>全平台只有一个 traceId 出口：{@link #HEADER} 请求头、{@link #MDC_KEY} 日志字段、
 * 响应体 {@code traceId} 与反馈接口回传的值必须是同一个字符串。历史上各过滤器各自
 * 生成雪花号，导致日志列和用户看到的号对不上；现在统一走 {@link #current()} 取值。</p>
 *
 * <p>格式兼容：上游没带号时仍生成雪花号（纯数字字符串，20 位以内），
 * 与历史数据同一号段，老记录可以直接对照；上游带了就用上游的，
 * 这样 LiteERP 这类调用方能把自家 traceId 传进来，串起跨服务链路。</p>
 */
public final class TraceIds {

    /** 上游透传用的请求头。 */
    public static final String HEADER = "X-Trace-Id";

    /** 日志 MDC 键，logback pattern 里是 {@code %X{traceId:-}}。 */
    public static final String MDC_KEY = "traceId";

    /** 与数据库 trace_id 列宽一致。 */
    private static final int MAX_LENGTH = 64;

    private TraceIds() {}

    /** 当前线程的 traceId；不在请求线程或未注入时为 null。 */
    public static String current() {
        return MDC.get(MDC_KEY);
    }

    /** 当前 traceId 优先，其次用上游请求头，都没有则生成。 */
    public static String currentOrHeader(String headerValue) {
        String current = current();
        if (current != null && !current.isBlank()) {
            return current;
        }
        return resolve(headerValue);
    }

    /** 规范化上游值：只保留可见 ASCII，超长截断，空白则生成新号。 */
    public static String resolve(String raw) {
        String cleaned = sanitize(raw);
        return cleaned != null ? cleaned : generate();
    }

    /** 生成新号，沿用雪花号段保持与历史数据可比。 */
    public static String generate() {
        return SnowflakeIds.nextString();
    }

    /** 清洗上游值；不合法时返回 null。 */
    public static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_LENGTH));
        for (int i = 0; i < raw.length() && sb.length() < MAX_LENGTH; i++) {
            char c = raw.charAt(i);
            boolean ok = (c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || c == '-'
                    || c == '_'
                    || c == '.';
            if (ok) {
                sb.append(c);
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    /** 写入 MDC，调用方负责清理。 */
    public static void put(String traceId) {
        if (traceId != null && !traceId.isBlank()) {
            MDC.put(MDC_KEY, traceId);
        }
    }

    public static void clear() {
        MDC.remove(MDC_KEY);
    }
}
