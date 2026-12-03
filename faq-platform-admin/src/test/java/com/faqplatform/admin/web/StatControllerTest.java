package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.statistic.QaStatAggregator;
import com.faqplatform.statistic.QaStatOverview;
import com.faqplatform.statistic.QaStatTrend;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 统计接口：历史回填按天逐日补齐、日期区间与跨度校验、租户来自令牌上下文。
 */
class StatControllerTest {

    private final QaStatOverview overview = mock(QaStatOverview.class);
    private final QaStatAggregator aggregator = mock(QaStatAggregator.class);
    private final QaStatTrend trend = mock(QaStatTrend.class);
    private final StatController controller = new StatController(overview, aggregator, trend);
    private final LocalDate today = LocalDate.now();

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    private void login() {
        TenantContext.set(new TenantInfo(7L, "admin", "trace-1", "zh-CN"));
    }

    @Test
    void backfillsEveryDayInRangeForCurrentTenant() {
        login();
        when(aggregator.aggregate(7L, today.minusDays(1))).thenReturn(1);
        when(aggregator.aggregate(7L, today)).thenReturn(0);

        ApiResponse<StatController.AggregateResult> response =
                controller.aggregate(today.minusDays(1), today);

        assertEquals(2, response.data().days());
        assertEquals(1, response.data().rows());
        verify(aggregator).aggregate(7L, today.minusDays(1));
        verify(aggregator).aggregate(7L, today);
    }

    @Test
    void singleDayRangeAggregatesExactlyOnce() {
        login();
        when(aggregator.aggregate(any(), any())).thenReturn(1);

        controller.aggregate(today, today);

        verify(aggregator, times(1)).aggregate(any(), any());
    }

    @Test
    void rejectsReversedRange() {
        login();
        BizException ex = assertThrows(BizException.class,
                () -> controller.aggregate(today, today.minusDays(1)));
        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
    }

    @Test
    void rejectsSpanLongerThanLimit() {
        login();
        BizException ex = assertThrows(BizException.class,
                () -> controller.aggregate(today.minusDays(31), today));
        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
    }

    @Test
    void rejectsFutureEndDate() {
        login();
        assertThrows(BizException.class, () -> controller.aggregate(today, today.plusDays(1)));
    }

    @Test
    void requiresTenantContext() {
        assertThrows(BizException.class, () -> controller.aggregate(today, today));
    }

    @Test
    void endpointReturnsDayAndRowCounts() throws Exception {
        login();
        when(aggregator.aggregate(any(), any())).thenReturn(1);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        mvc.perform(post("/api/v1/tenant/stat/aggregate")
                        .param("from", today.minusDays(1).toString())
                        .param("to", today.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.days").value(2))
                .andExpect(jsonPath("$.data.rows").value(2));
    }

    @Test
    void overviewRejectsDaysOutOfRange() {
        login();

        BizException tooLarge = assertThrows(BizException.class, () -> controller.overview(91));
        assertEquals(ErrorCode.PARAM_INVALID, tooLarge.errorCode());

        BizException tooSmall = assertThrows(BizException.class, () -> controller.overview(0));
        assertEquals(ErrorCode.PARAM_INVALID, tooSmall.errorCode());
    }

    @Test
    void overviewPassesValidDaysThrough() {
        login();
        when(overview.overview(7L, 30)).thenReturn(null);

        controller.overview(30);

        verify(overview).overview(7L, 30);
    }
}
