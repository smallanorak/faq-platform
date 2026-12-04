package com.faqplatform.admin.web;

import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.statistic.PlatformUsageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台端跨租户用量视图（{@code X-Platform-Token}）。
 *
 * <p>治理租户不只看「建了几个租户」，还要看「各自用了多少」：给谁扩容、谁的配额闲着、
 * 哪个租户命中率异常低需要补 FAQ，都依赖这一张表。租户侧接口只能看自己，所以必须由平台端提供。</p>
 */
@Tag(name = "平台-用量视图", description = "跨租户调用量、命中率、耗时与 FAQ 存量")
@SecurityRequirement(name = "platform-token")
@RestController
@RequestMapping("/api/v1/platform/usage")
public class PlatformUsageController {

    private final PlatformUsageQuery platformUsageQuery;

    public PlatformUsageController(PlatformUsageQuery platformUsageQuery) {
        this.platformUsageQuery = platformUsageQuery;
    }

    @Operation(summary = "跨租户用量",
            description = "days 为窗口天数（含今天，默认 7，越界值由服务端裁剪）；"
                    + "未产生调用的租户也会返回，计数为 0")
    @GetMapping
    public ApiResponse<PlatformUsageQuery.Report> usage(@RequestParam(defaultValue = "7") int days) {
        return ApiResponse.ok(platformUsageQuery.report(days));
    }
}
