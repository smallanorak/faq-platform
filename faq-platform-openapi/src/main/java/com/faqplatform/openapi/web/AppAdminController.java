package com.faqplatform.openapi.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.openapi.service.AppCredentialService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台端接入应用治理（{@code X-Platform-Token}）：签发、轮换、启停、删除外部系统的调用凭据。
 *
 * <p>放在 openapi 模块而不是 admin 模块：凭据的读写、加密与缓存都在本模块，
 * 治理接口贴着它实现，避免 admin 反向依赖接入层。平台令牌由
 * {@code PlatformAuthFilter} 在 {@code /api/v1/platform/*} 上统一校验，本类不再重复鉴权。</p>
 */
@Tag(name = "平台-接入应用", description = "签发、轮换、启停接入方凭据")
@SecurityRequirement(name = "platform-token")
@RestController
@RequestMapping("/api/v1/platform/app")
public class AppAdminController {

    private final AppCredentialService appCredentialService;

    public AppAdminController(AppCredentialService appCredentialService) {
        this.appCredentialService = appCredentialService;
    }

    @Operation(summary = "接入应用列表", description = "数据库应用与配置文件应用合并展示，密钥一律掩码")
    @GetMapping
    public ApiResponse<List<AppCredentialService.AppView>> list() {
        return ApiResponse.ok(appCredentialService.list());
    }

    @Operation(
            summary = "签发接入凭据",
            description = "密钥用 AES-256-GCM 加密入库，响应只回显掩码；maxQps 为应用级限流，expiresAt 为凭据到期时间；ipRules 必填，至少一条启用且未过期的 CIDR")
    @PostMapping
    public ApiResponse<AppCredentialService.AppView> create(@Valid @RequestBody CreateRequest request) {
        return ApiResponse.ok(appCredentialService.create(
                new AppCredentialService.CreateCommand(
                        request.appId(),
                        request.tenantId(),
                        request.name(),
                        request.secret(),
                        request.enabled() == null || request.enabled(),
                        request.maxQps(),
                        request.expiresAt(),
                        request.ipPolicyMode(),
                        toIpRules(request.ipRules())),
                operator()));
    }

    @Operation(
            summary = "修改应用或轮换密钥",
            description = "appSecret 非空即轮换；appId 不可改；maxQps 传 0 取消应用级覆盖；clearExpiresAt=true 清空过期时间")
    @PutMapping("/{appId}")
    public ApiResponse<AppCredentialService.AppView> update(
            @PathVariable String appId, @Valid @RequestBody UpdateRequest request) {
        return ApiResponse.ok(appCredentialService.update(
                appId,
                new AppCredentialService.UpdateCommand(
                        request.tenantId(),
                        request.name(),
                        request.enabled(),
                        request.secret(),
                        request.maxQps(),
                        request.expiresAt(),
                        request.clearExpiresAt()),
                operator()));
    }

    @Operation(summary = "读取 IP 白名单", description = "平台端替租户看一眼当前生效的 IP 策略与 CIDR 规则；配置文件应用只读")
    @GetMapping("/{appId}/ip-policy")
    public ApiResponse<AppCredentialService.IpPolicyView> getIpPolicy(@PathVariable String appId) {
        return ApiResponse.ok(appCredentialService.getIpPolicy(appCredentialService.tenantIdOf(appId), appId));
    }

    @Operation(summary = "保存 IP 白名单", description = "覆盖式保存，与租户控制台同一套校验；OBSERVE 只记录，ENFORCE 拦截")
    @PutMapping("/{appId}/ip-policy")
    public ApiResponse<AppCredentialService.IpPolicyView> updateIpPolicy(
            @PathVariable String appId, @RequestBody IpPolicyRequest request) {
        return ApiResponse.ok(appCredentialService.updateIpPolicy(
                appCredentialService.tenantIdOf(appId),
                appId,
                new AppCredentialService.IpPolicyCommand(request.mode(), toIpRules(request.rules())),
                null,
                operator()));
    }

    /** 请求体里的 IP 规则转成服务层命令；null 与空列表等价，由服务层统一判必填。 */
    private static List<AppCredentialService.IpRuleCommand> toIpRules(List<IpRuleRequest> rules) {
        if (rules == null) {
            return List.of();
        }
        return rules.stream()
                .map(rule -> new AppCredentialService.IpRuleCommand(
                        rule.cidr(), rule.remark(), rule.enabled(), rule.expiresAt()))
                .toList();
    }

    @Operation(summary = "应急关闭 IP 策略", description = "租户管理员失联时由平台强制改为 OFF；不删除规则，租户恢复后可重新开启")
    @PutMapping("/{appId}/ip-policy/off")
    public ApiResponse<AppCredentialService.AppView> forceIpPolicyOff(@PathVariable String appId) {
        return ApiResponse.ok(appCredentialService.forceIpPolicyOff(appId, operator()));
    }

    @Operation(summary = "删除接入应用", description = "软删；历史调用日志仍可按 appId 追溯")
    @DeleteMapping("/{appId}")
    public ApiResponse<Void> delete(@PathVariable String appId) {
        appCredentialService.delete(appId, operator());
        return ApiResponse.ok(null);
    }

    /** 手动失效本实例凭据缓存；多实例下其余实例仍等 TTL。 */
    @Operation(summary = "手动失效凭据缓存")
    @PostMapping("/{appId}/invalidate")
    public ApiResponse<Void> invalidate(@PathVariable String appId) {
        appCredentialService.invalidate(appId);
        return ApiResponse.ok(null);
    }

    /** 平台端没有租户上下文，审计里的 operator 取平台令牌名（PlatformAuthFilter 写进了 appId 位）。 */
    private String operator() {
        TenantInfo info = TenantContext.get();
        return info == null || info.appId() == null ? "platform" : info.appId();
    }

    /**
     * @param appId     应用标识，小写字母/数字/中划线，2-64 位
     * @param tenantId  绑定租户
     * @param name      应用名称，可空
     * @param secret    签名密钥明文，≥16 位
     * @param enabled   是否立即启用，缺省 true
     * @param maxQps    应用级 QPS 上限，0 或不传表示跟随租户配额
     * @param expiresAt 凭据过期时间（ISO-8601），不传表示永不过期
     * @param ipPolicyMode 初始 IP 策略，不传按 ENFORCE
     * @param ipRules      初始白名单，必填，至少一条启用且未过期
     */
    public record CreateRequest(
            @NotBlank String appId,
            @NotNull Long tenantId,
            String name,
            @NotBlank @Size(min = 16) String secret,
            Boolean enabled,
            Integer maxQps,
            Instant expiresAt,
            String ipPolicyMode,
            List<IpRuleRequest> ipRules) {

        /** 不带配额、过期时间与白名单的简写；白名单缺失会被服务层拒绝。 */
        public CreateRequest(String appId, Long tenantId, String name, String secret, Boolean enabled) {
            this(appId, tenantId, name, secret, enabled, null, null, null, null);
        }
    }

    /**
     * @param tenantId       新租户，null 不改
     * @param name           新名称，null 不改
     * @param enabled        启停，null 不改
     * @param secret         新密钥，null/空不轮换
     * @param maxQps         应用级 QPS 上限，null 不改，0 取消覆盖
     * @param expiresAt      新过期时间，null 不改
     * @param clearExpiresAt true 表示清成永不过期
     */
    public record UpdateRequest(
            Long tenantId,
            String name,
            Boolean enabled,
            String secret,
            Integer maxQps,
            Instant expiresAt,
            Boolean clearExpiresAt) {

        /** 只改元信息或轮换密钥的简写。 */
        public UpdateRequest(Long tenantId, String name, Boolean enabled, String secret) {
            this(tenantId, name, enabled, secret, null, null, null);
        }
    }

    /** @param mode OFF / OBSERVE / ENFORCE */
    public record IpPolicyRequest(String mode, List<IpRuleRequest> rules) {}

    /**
     * @param cidr      CIDR 或单个 IP
     * @param remark    备注，便于辨认是哪个出口
     * @param enabled   是否启用
     * @param expiresAt 到期时间，null 表示长期有效
     */
    public record IpRuleRequest(
            @Size(max = 64) String cidr, @Size(max = 255) String remark, Boolean enabled, Instant expiresAt) {}
}
