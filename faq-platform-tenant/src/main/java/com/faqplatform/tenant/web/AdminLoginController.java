package com.faqplatform.tenant.web;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.ClientIpResolver;
import com.faqplatform.core.web.LoginAttemptLimiter;
import com.faqplatform.tenant.service.AdminTokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理台账号密码登录。
 *
 * <p>以前的入口要运维手填管理端令牌，实际使用里既难记也容易在群里流转。
 * 这里提供账号密码换令牌：校验通过后签发一枚绑定租户的管理端令牌（写入 {@code admin_token}），
 * 前端只保存在 sessionStorage，用户全程不接触令牌原文。</p>
 *
 * <p>会话策略：同一用户名只保留一个有效会话，重新登录会让旧会话立即失效；
 * 退出登录直接把令牌行标记删除，缓存随即失效。</p>
 */
@Tag(name = "管理台-登录", description = "账号密码换取管理端令牌，替代手填 X-Admin-Token")
@RestController
@RequestMapping("/api/v1/admin/auth")
public class AdminLoginController {

    private static final Logger log = LoggerFactory.getLogger(AdminLoginController.class);

    // 会话令牌名要落 admin_token.name，必须符合 [A-Za-z0-9._-] 且 2-64 位，冒号不合法
    private static final String SESSION_NAME_PREFIX = "login-";
    private static final String SQL_PURGE =
            "UPDATE admin_token SET deleted = 1, enabled = 0 WHERE name = ? AND deleted = 0";
    private static final String SQL_IDS_BY_NAME = "SELECT id FROM admin_token WHERE name = ? AND deleted = 0";
    private static final String SQL_DROP_BY_HASH =
            "UPDATE admin_token SET deleted = 1, enabled = 0 WHERE token_hash = ? AND deleted = 0";

    private static final String RATE_LIMIT_KEY_PREFIX = "admin-login:";

    private final AdminLoginProperties properties;
    private final AdminTokenService tokenService;
    private final AdminTokenStore store;
    private final JdbcTemplate jdbcTemplate;
    private final LoginAttemptLimiter loginAttemptLimiter;
    private final ClientIpResolver clientIpResolver;

    public AdminLoginController(
            AdminLoginProperties properties,
            AdminTokenService tokenService,
            AdminTokenStore store,
            JdbcTemplate jdbcTemplate,
            LoginAttemptLimiter loginAttemptLimiter,
            ClientIpResolver clientIpResolver) {
        this.properties = properties;
        this.tokenService = tokenService;
        this.store = store;
        this.jdbcTemplate = jdbcTemplate;
        this.loginAttemptLimiter = loginAttemptLimiter;
        this.clientIpResolver = clientIpResolver;
    }

    @Operation(summary = "账号密码登录", description = "成功后返回管理端令牌；配置了平台令牌时一并下发")
    @PostMapping("/login")
    public ApiResponse<LoginResult> login(
            @Valid @RequestBody LoginCommand command, HttpServletRequest http) {
        if (!properties.usable()) {
            throw new BizException(ErrorCode.NOT_FOUND, "账号密码登录未开放，请使用管理端令牌");
        }
        // 复用门户登录同一套限流（单实例内存 / 多实例 Redis）：按来源 IP + 用户名计数，防无限爆破
        String ip = clientIpResolver.resolve(http);
        if (!loginAttemptLimiter.tryAcquire(RATE_LIMIT_KEY_PREFIX + ip + ":" + digest(command.username()))) {
            log.warn("管理台登录过于频繁，已限流：ip={}", ip);
            throw new BizException(ErrorCode.RATE_LIMITED, "登录尝试过于频繁，请稍后再试");
        }
        boolean userOk = constantEquals(properties.username(), command.username());
        boolean passOk = constantEquals(properties.password(), command.password());
        if (!userOk || !passOk) {
            log.warn("管理台登录失败：username={}", command.username());
            throw new BizException(ErrorCode.AUTH_SIGN_INVALID, "用户名或密码错误");
        }
        String name = SESSION_NAME_PREFIX + properties.username().trim();
        int dropped = jdbcTemplate.update(SQL_PURGE, name);
        if (dropped > 0) {
            store.invalidate();
        }
        AdminTokenService.IssuedToken issued = tokenService.create(
                new AdminTokenService.CreateCommand(
                        name, null, properties.tenantId(), properties.role(), true, "账号密码登录会话"),
                properties.username());
        log.info("管理台登录成功：tenantId={}, role={}", issued.tenantId(), issued.role());
        return ApiResponse.ok(new LoginResult(
                issued.token(),
                properties.username(),
                issued.tenantId(),
                issued.role(),
                blankToNull(properties.platformToken())));
    }

    @Operation(summary = "退出登录", description = "吊销当前会话令牌")
    @PostMapping("/logout")
    public ApiResponse<Void> logout(@RequestHeader(value = "X-Admin-Token", required = false) String adminToken) {
        if (adminToken != null && !adminToken.isBlank()) {
            int dropped = jdbcTemplate.update(SQL_DROP_BY_HASH, AdminTokenStore.sha256(adminToken.trim()));
            if (dropped > 0) {
                store.invalidate();
            }
        }
        return ApiResponse.ok(null);
    }

    @Operation(summary = "当前会话", description = "确认令牌仍然有效，并返回绑定的租户与角色")
    @GetMapping("/me")
    public ApiResponse<SessionView> me(@RequestHeader(value = "X-Admin-Token", required = false) String adminToken) {
        AdminProperties.AdminToken token = store.find(adminToken).orElse(null);
        if (token == null) {
            throw new BizException(ErrorCode.AUTH_SIGN_INVALID, "会话已失效，请重新登录");
        }
        return ApiResponse.ok(new SessionView(token.displayName(), token.tenantId(), token.role()));
    }

    /** 常量时间比较：避免按字符提前返回泄露前缀。 */
    private static boolean constantEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** 用户名摘要（12 位十六进制），限流键不落明文用户名，避免超长或特殊字符污染计数键。 */
    private static String digest(String username) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((username == null ? "" : username).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 6);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 登录入参。 */
    public record LoginCommand(@NotBlank String username, @NotBlank String password) {}

    /**
     * 登录结果。
     *
     * @param token         管理端令牌，前端放 sessionStorage，请求时走 X-Admin-Token
     * @param username      登录用户名
     * @param tenantId      令牌绑定的租户
     * @param role          令牌角色
     * @param platformToken 可选平台治理令牌，为空表示该账号只能管租户侧
     */
    public record LoginResult(String token, String username, Long tenantId, String role, String platformToken) {}

    /** 当前会话视图。 */
    public record SessionView(String username, Long tenantId, String role) {}
}
