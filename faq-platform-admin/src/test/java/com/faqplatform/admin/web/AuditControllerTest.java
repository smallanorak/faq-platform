package com.faqplatform.admin.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.statistic.AuditLogQuery;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 租户侧审计：租户号强制取自令牌上下文，过滤条件原样透传。
 */
class AuditControllerTest {

    private final AuditLogQuery auditLogQuery = mock(AuditLogQuery.class);
    private final AuditController controller = new AuditController(auditLogQuery);

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    @Test
    void tenantIdComesFromTokenNotFromRequest() {
        TenantContext.set(new TenantInfo(7L, "admin", "trace-1", "zh-CN"));
        when(auditLogQuery.page(any(AuditLogQuery.AuditFilter.class), anyInt(), anyInt()))
                .thenReturn(PageResult.of(0, 1, 20, List.of()));
        LocalDate from = LocalDate.now().minusDays(3);

        controller.page(1, 20, "FAQ_PUBLISH", "ops", from, LocalDate.now());

        ArgumentCaptor<AuditLogQuery.AuditFilter> captor = ArgumentCaptor.forClass(AuditLogQuery.AuditFilter.class);
        verify(auditLogQuery)
                .page(captor.capture(), org.mockito.ArgumentMatchers.eq(1), org.mockito.ArgumentMatchers.eq(20));
        AuditLogQuery.AuditFilter filter = captor.getValue();
        assertEquals(7L, filter.tenantId(), "租户号必须来自令牌");
        assertEquals("FAQ_PUBLISH", filter.action());
        assertEquals("ops", filter.operator());
        assertEquals(from, filter.from());
    }

    @Test
    void rejectsReversedRange() {
        TenantContext.set(new TenantInfo(7L, "admin", "trace-1", "zh-CN"));
        BizException ex = assertThrows(
                BizException.class,
                () -> controller.page(
                        1, 20, null, null, LocalDate.now(), LocalDate.now().minusDays(1)));
        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
    }

    @Test
    void allowsEmptyFilters() {
        TenantContext.set(new TenantInfo(7L, "admin", "trace-1", "zh-CN"));
        when(auditLogQuery.page(any(AuditLogQuery.AuditFilter.class), anyInt(), anyInt()))
                .thenReturn(PageResult.of(0, 1, 20, List.of()));

        controller.page(1, 20, null, null, null, null);

        ArgumentCaptor<AuditLogQuery.AuditFilter> captor = ArgumentCaptor.forClass(AuditLogQuery.AuditFilter.class);
        verify(auditLogQuery).page(captor.capture(), anyInt(), anyInt());
        assertEquals(7L, captor.getValue().tenantId());
    }
}
