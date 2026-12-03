package com.faqplatform.core.web;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;

/**
 * 分页与时间窗口的统一边界。
 * <p>此前 200 / 90 / 31 三个阈值散落在 4 个类里，改一处漏三处；这里收敛成唯一来源。</p>
 */
public final class Limits {

    /** 分页单页上限，超出按上限截断并在响应里回显实际值。 */
    public static final int MAX_PAGE_SIZE = 200;

    /** 统计与待办类接口的最大回溯天数。 */
    public static final int MAX_WINDOW_DAYS = 90;

    /** 历史聚合补算单次最大跨度（天）。 */
    public static final int MAX_BACKFILL_DAYS = 31;

    private Limits() {
    }

    /** 页码下限 1。 */
    public static int page(int page) {
        return Math.max(page, 1);
    }

    /** 单页条数夹到 [1, {@value #MAX_PAGE_SIZE}]。 */
    public static int size(int size) {
        return Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
    }

    /** 条数上限（待办类 short list 与分页同口径）。 */
    public static int limit(int limit) {
        return size(limit);
    }

    /** 天数夹到 [1, max]。 */
    public static int days(int days, int max) {
        return Math.min(Math.max(days, 1), max);
    }

    /** 天数越界直接拒绝，不静默改写调用方语义。 */
    public static void requireDays(int days, int max, String field) {
        if (days < 1 || days > max) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 取值范围 1-" + max);
        }
    }
}
