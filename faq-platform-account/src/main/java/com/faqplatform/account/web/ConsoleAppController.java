package com.faqplatform.account.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.openapi.service.AppCredentialService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 门户凭据自助：申请、轮换、启停、删除。
 *
 * <p>租户身份只来自会话（{@link ConsoleAuthFilter} 写入的租户上下文），请求体里没有
 * tenantId 可填；归属校验在服务层再做一次，跨租户 appId 一律按「不存在」处理。</p>
 */
@Tag(name = "门户-接入凭据", description = "申请、轮换、启停外部系统调用凭据")
@RestController
@RequestMapping("/api/v1/console/apps")
@ConditionalOnProperty(prefix = "faq.console", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ConsoleAppController {

    private final AppCredentialService appCredentialService;
    private final int maxAppsPerTenant;

    public ConsoleAppController(
            AppCredentialService appCredentialService,
            @Value("${faq.console.max-apps-per-tenant:3}") int maxAppsPerTenant) {
        this.appCredentialService = appCredentialService;
        this.maxAppsPerTenant = maxAppsPerTenant;
    }

    @Operation(summary = "我的凭据列表", description = "密钥只回掩码；配置文件声明的凭据标记为 CONFIG，不可在此修改")
    @GetMapping
    public ApiResponse<List<AppCredentialService.ConsoleAppView>> list() {
        return ApiResponse.ok(appCredentialService.listForTenant(requireTenantId()));
    }

    @Operation(
            summary = "申请凭据",
            description = "appId 与 secret 由服务端生成，明文 secret 只在本次响应出现一次；ipRules 必填，至少一条启用且未过期的 CIDR，创建后仍可修改")
    @PostMapping
    public ApiResponse<AppCredentialService.IssuedApp> create(
            @Valid @RequestBody CreateRequest request, HttpServletRequest http) {
        long tenantId = requireTenantId();
        long userId = requireUserId(http);
        if (appCredentialService.countForTenant(tenantId) >= maxAppsPerTenant) {
            throw new BizException(ErrorCode.PARAM_INVALID, "每个租户最多 " + maxAppsPerTenant + " 个接入凭据，请停用不用的或联系升级");
        }
        List<AppCredentialService.IpRuleCommand> ipRules = request.ipRules() == null
                ? List.of()
                : request.ipRules().stream()
                        .map(rule -> new AppCredentialService.IpRuleCommand(
                                rule.cidr(), rule.remark(), rule.enabled(), rule.expiresAt()))
                        .toList();
        return ApiResponse.ok(appCredentialService.createForTenant(
                tenantId, request.name(), request.remark(), ipRules, request.ipPolicyMode(), userId, operator(userId)));
    }

    @Operation(summary = "轮换密钥", description = "旧密钥立即失效；新密钥只在本次响应出现一次")
    @PostMapping("/{appId}/rotate")
    public ApiResponse<AppCredentialService.IssuedApp> rotate(@PathVariable String appId, HttpServletRequest http) {
        long userId = requireUserId(http);
        return ApiResponse.ok(appCredentialService.rotateForTenant(requireTenantId(), appId, operator(userId)));
    }

    @Operation(summary = "修改凭据", description = "启停、改名、设过期时间；密钥轮换走 rotate")
    @PutMapping("/{appId}")
    public ApiResponse<AppCredentialService.ConsoleAppView> update(
            @PathVariable String appId, @Valid @RequestBody UpdateRequest request, HttpServletRequest http) {
        long userId = requireUserId(http);
        return ApiResponse.ok(appCredentialService.updateForTenant(
                requireTenantId(),
                appId,
                new AppCredentialService.SelfUpdateCommand(
                        request.name(),
                        request.enabled(),
                        request.maxQps(),
                        request.expiresAt(),
                        request.clearExpiresAt()),
                operator(userId)));
    }

    @Operation(summary = "删除凭据", description = "软删；历史调用日志仍可解析 appId")
    @DeleteMapping("/{appId}")
    public ApiResponse<Void> delete(@PathVariable String appId, HttpServletRequest http) {
        long userId = requireUserId(http);
        appCredentialService.deleteForTenant(requireTenantId(), appId, operator(userId));
        return ApiResponse.ok(null);
    }

    @Operation(summary = "读取 IP 策略", description = "返回模式与 CIDR 规则；配置文件应用只读")
    @GetMapping("/{appId}/ip-policy")
    public ApiResponse<AppCredentialService.IpPolicyView> getIpPolicy(@PathVariable String appId) {
        return ApiResponse.ok(appCredentialService.getIpPolicy(requireTenantId(), appId));
    }

    @Operation(summary = "保存 IP 策略", description = "覆盖式保存；OBSERVE 只记录，ENFORCE 拦截")
    @PutMapping("/{appId}/ip-policy")
    public ApiResponse<AppCredentialService.IpPolicyView> updateIpPolicy(
            @PathVariable String appId, @RequestBody IpPolicyRequest request, HttpServletRequest http) {
        long userId = requireUserId(http);
        List<AppCredentialService.IpRuleCommand> rules = request.rules() == null
                ? List.of()
                : request.rules().stream()
                        .map(rule -> new AppCredentialService.IpRuleCommand(
                                rule.cidr(), rule.remark(), rule.enabled(), rule.expiresAt()))
                        .toList();
        return ApiResponse.ok(appCredentialService.updateIpPolicy(
                requireTenantId(),
                appId,
                new AppCredentialService.IpPolicyCommand(request.mode(), rules),
                userId,
                operator(userId)));
    }

    private long requireTenantId() {
        TenantInfo info = TenantContext.get();
        if (info == null || info.tenantId() == null) {
            throw new BizException(ErrorCode.TENANT_MISSING);
        }
        return info.tenantId();
    }

    private long requireUserId(HttpServletRequest request) {
        Object value = request.getAttribute(ConsoleAuthFilter.USER_ID_ATTR);
        if (value instanceof Long userId) {
            return userId;
        }
        throw new BizException(ErrorCode.USR_LOGIN_REQUIRED);
    }

    private static String operator(long userId) {
        return "user:" + userId;
    }

    /**
     * @param name    应用名称，可空（默认用「默认应用」）
     * @param remark  备注：用途、联系人，可空
     */
    public record CreateRequest(
            @Size(max = 64, message = "应用名称不能超过 64 字") String name,
            @Size(max = 255, message = "备注不能超过 255 字") String remark,
            String ipPolicyMode,
            List<IpRuleRequest> ipRules) {}

    /**
     * @param name           新名称，null 不改
     * @param enabled        启停，null 不改
     * @param maxQps         应用级 QPS，null 不改；0 表示跟随租户配额
     * @param expiresAt      新过期时间，null 不改
     * @param clearExpiresAt true 表示改为永不过期
     */
    public record UpdateRequest(
            @Size(max = 64, message = "应用名称不能超过 64 字") String name,
            Boolean enabled,
            Integer maxQps,
            Instant expiresAt,
            Boolean clearExpiresAt) {}

    public record IpPolicyRequest(String mode, List<IpRuleRequest> rules) {}

    public record IpRuleRequest(
            @Size(max = 64, message = "CIDR 不能超过 64 字") String cidr,
            @Size(max = 255, message = "备注不能超过 255 字") String remark,
            Boolean enabled,
            Instant expiresAt) {}
}
