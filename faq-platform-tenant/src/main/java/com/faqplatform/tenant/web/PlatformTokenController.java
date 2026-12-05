package com.faqplatform.tenant.web;

import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.tenant.service.AdminTokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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
 * 平台端管理端令牌治理（{@code X-Platform-Token}）。
 *
 * <p>和 {@code PlatformTenantController} 一样放在 tenant 模块：令牌的存储、缓存与鉴权都在这里，
 * 治理接口贴着实现走，不引入 admin → tenant 的依赖。</p>
 *
 * <p>明文令牌只在「创建」和「轮换」的响应里出现一次；列表只回名字、租户、角色与状态。</p>
 */
@Tag(name = "平台-管理令牌", description = "在线签发、启停、轮换、吊销管理端令牌")
@SecurityRequirement(name = "platform-token")
@RestController
@RequestMapping("/api/v1/platform/token")
public class PlatformTokenController {

    private final AdminTokenService adminTokenService;

    public PlatformTokenController(AdminTokenService adminTokenService) {
        this.adminTokenService = adminTokenService;
    }

    @Operation(summary = "管理端令牌列表", description = "不含明文与摘要；enabled=false 表示已停用")
    @GetMapping
    public ApiResponse<List<AdminTokenService.TokenView>> list() {
        return ApiResponse.ok(adminTokenService.list());
    }

    @Operation(
            summary = "签发管理端令牌",
            description = "token 不传则自动生成（faq_ + 32 字节）；明文只在本次响应出现。" + "ReadOnly 角色只允许 GET，且不能执行任何写操作。")
    @PostMapping
    public ApiResponse<AdminTokenService.IssuedToken> create(@Valid @RequestBody CreateRequest request) {
        return ApiResponse.ok(adminTokenService.create(
                new AdminTokenService.CreateCommand(
                        request.name(),
                        request.token(),
                        request.tenantId(),
                        request.role(),
                        request.enabled(),
                        request.remark()),
                AdminTokenService.currentOperator()));
    }

    @Operation(
            summary = "修改令牌或启停",
            description = "name/role/enabled/remark 为 null 时不改；remark 传空串表示清空。" + "不允许停用最后一个启用中的 TENANT_ADMIN。")
    @PutMapping("/{id}")
    public ApiResponse<AdminTokenService.TokenView> update(
            @PathVariable Long id, @Valid @RequestBody UpdateRequest request) {
        return ApiResponse.ok(adminTokenService.update(
                id,
                new AdminTokenService.UpdateCommand(
                        request.name(), request.role(), request.enabled(), request.remark()),
                AdminTokenService.currentOperator()));
    }

    @Operation(summary = "轮换令牌", description = "生成新明文并立即替换摘要，旧令牌失效；明文只返回一次")
    @PostMapping("/{id}/rotate")
    public ApiResponse<AdminTokenService.IssuedToken> rotate(@PathVariable Long id) {
        return ApiResponse.ok(adminTokenService.rotate(id, AdminTokenService.currentOperator()));
    }

    @Operation(summary = "吊销令牌", description = "软删；不允许吊销最后一个启用中的 TENANT_ADMIN")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        adminTokenService.delete(id, AdminTokenService.currentOperator());
        return ApiResponse.ok(null);
    }

    /**
     * @param name     令牌名，2-64 位，创建后写进审计 operator
     * @param token    自定义明文；为空则自动生成
     * @param tenantId 绑定租户，必填
     * @param role     TENANT_ADMIN（默认）/ READONLY
     * @param enabled  是否立即启用，默认 true
     * @param remark   备注
     */
    public record CreateRequest(
            @NotBlank String name, String token, @NotNull Long tenantId, String role, Boolean enabled, String remark) {}

    /**
     * @param name    新名字，null 不改
     * @param role    新角色，null 不改
     * @param enabled 启停，null 不改
     * @param remark  新备注，null 不改，空串清空
     */
    public record UpdateRequest(String name, String role, Boolean enabled, String remark) {}
}
