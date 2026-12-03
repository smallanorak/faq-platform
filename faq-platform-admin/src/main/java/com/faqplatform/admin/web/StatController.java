package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.statistic.QaStatOverview;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 租户问答概览：命中率、未命中问题、负反馈数。
 */
@RestController
@RequestMapping("/api/v1/tenant/stat")
public class StatController {

    private final QaStatOverview statOverview;

    public StatController(QaStatOverview statOverview) {
        this.statOverview = statOverview;
    }

    @GetMapping("/overview")
    public ApiResponse<QaStatOverview.Overview> overview(@RequestParam(defaultValue = "7") int days) {
        return ApiResponse.ok(statOverview.overview(TenantContext.requireTenantId(), days));
    }
}
