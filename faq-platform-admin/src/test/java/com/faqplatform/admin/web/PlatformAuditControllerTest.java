package com.faqplatform.admin.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.statistic.AuditLogQuery;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 平台端跨租户审计检索：条件透传、租户号可省略、日期区间校验。
 */
class PlatformAuditControllerTest {

    private final AuditLogQuery auditLogQuery = mock(AuditLogQuery.class);
    private final PlatformAuditController controller = new PlatformAuditController(auditLogQuery);

    @Test
    void passesAllFiltersThrough() {
        LocalDate from = LocalDate.now().minusDays(7);
        LocalDate to = LocalDate.now();
        when(auditLogQuery.pageCross(any(AuditLogQuery.AuditFilter.class), anyInt(), anyInt()))
                .thenReturn(PageResult.of(0, 1, 20, List.of()));

        controller.page(1L, "FAQ_PUBLISH", "ops", from, to, 2, 50);

        ArgumentCaptor<AuditLogQuery.AuditFilter> captor = ArgumentCaptor.forClass(AuditLogQuery.AuditFilter.class);
        verify(auditLogQuery)
                .pageCross(captor.capture(), org.mockito.ArgumentMatchers.eq(2), org.mockito.ArgumentMatchers.eq(50));
        AuditLogQuery.AuditFilter filter = captor.getValue();
        assertEquals(1L, filter.tenantId());
        assertEquals("FAQ_PUBLISH", filter.action());
        assertEquals("ops", filter.operator());
        assertEquals(from, filter.from());
        assertEquals(to, filter.to());
    }

    @Test
    void tenantIsOptionalForCrossTenantSearch() {
        when(auditLogQuery.pageCross(any(AuditLogQuery.AuditFilter.class), anyInt(), anyInt()))
                .thenReturn(PageResult.of(0, 1, 20, List.of()));

        controller.page(null, null, null, null, null, 1, 20);

        ArgumentCaptor<AuditLogQuery.AuditFilter> captor = ArgumentCaptor.forClass(AuditLogQuery.AuditFilter.class);
        verify(auditLogQuery).pageCross(captor.capture(), anyInt(), anyInt());
        assertNull(captor.getValue().tenantId(), "不传租户号表示全部租户");
    }

    @Test
    void rejectsReversedDateRange() {
        BizException ex = assertThrows(
                BizException.class,
                () -> controller.page(
                        null, null, null, LocalDate.now(), LocalDate.now().minusDays(1), 1, 20));
        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
    }

    @Test
    void returnsEntryWithTenantId() {
        AuditLogQuery.AuditEntry entry =
                new AuditLogQuery.AuditEntry(1L, 9L, "FAQ_DELETE", "faq:1", null, "ops", Instant.now());
        when(auditLogQuery.pageCross(any(AuditLogQuery.AuditFilter.class), anyInt(), anyInt()))
                .thenReturn(PageResult.of(1, 1, 20, List.of(entry)));

        assertEquals(
                9L,
                controller
                        .page(null, null, null, null, null, 1, 20)
                        .data()
                        .records()
                        .get(0)
                        .tenantId());
    }
}
