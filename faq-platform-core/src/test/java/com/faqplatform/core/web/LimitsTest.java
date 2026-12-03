package com.faqplatform.core.web;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 统一边界：分页与时间窗口只有一处实现，越界行为必须与文档一致。
 */
class LimitsTest {

    @Test
    void sizeIsClampedIntoRange() {
        assertEquals(1, Limits.size(0));
        assertEquals(1, Limits.size(-5));
        assertEquals(50, Limits.size(50));
        assertEquals(Limits.MAX_PAGE_SIZE, Limits.size(10_000));
        assertEquals(Limits.MAX_PAGE_SIZE, Limits.limit(999));
    }

    @Test
    void pageNeverGoesBelowOne() {
        assertEquals(1, Limits.page(0));
        assertEquals(1, Limits.page(-3));
        assertEquals(4, Limits.page(4));
    }

    @Test
    void daysAreClampedOnBothEnds() {
        assertEquals(1, Limits.days(0, Limits.MAX_WINDOW_DAYS));
        assertEquals(Limits.MAX_WINDOW_DAYS, Limits.days(365, Limits.MAX_WINDOW_DAYS));
        assertEquals(7, Limits.days(7, Limits.MAX_WINDOW_DAYS));
    }

    @Test
    void requireDaysRejectsOutOfRange() {
        BizException ex = assertThrows(BizException.class,
                () -> Limits.requireDays(91, Limits.MAX_WINDOW_DAYS, "days"));
        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
        assertEquals("days 取值范围 1-90", ex.getMessage());

        assertThrows(BizException.class, () -> Limits.requireDays(0, Limits.MAX_WINDOW_DAYS, "days"));
        Limits.requireDays(90, Limits.MAX_WINDOW_DAYS, "days");
    }

    @Test
    void enumParamsAllowsEmptyAndRejectsUnknown() {
        assertNull(EnumParams.parse(Sample.class, null, "status"));
        assertNull(EnumParams.parse(Sample.class, "  ", "status"));
        assertEquals(Sample.ACTIVE, EnumParams.parse(Sample.class, "active", "status"));

        BizException ex = assertThrows(BizException.class,
                () -> EnumParams.parse(Sample.class, "deleted", "status"));
        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
        assertEquals("status 仅支持 ACTIVE/CLOSED", ex.getMessage());
    }

    private enum Sample {
        ACTIVE, CLOSED
    }
}
