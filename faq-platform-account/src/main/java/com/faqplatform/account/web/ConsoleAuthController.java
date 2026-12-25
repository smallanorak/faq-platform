package com.faqplatform.account.web;

import com.faqplatform.account.config.ConsoleProperties;
import com.faqplatform.account.config.SmsProperties;
import com.faqplatform.account.crypto.PhoneCodec;
import com.faqplatform.account.service.LoginRateLimitStore;
import com.faqplatform.account.service.SmsCodeService;
import com.faqplatform.account.service.UserAccountService;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.ClientIpResolver;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 门户登录注册接口。
 *
 * <p>会话令牌只写 Cookie（HttpOnly），不进响应体：前端拿不到令牌，XSS 也偷不走；
 * 同时下发可读的 CSRF Cookie，写请求由前端放进 X-CSRF-Token 头。</p>
 *
 * <p>公开路径只有发码、注册、登录三个，由 {@link ConsoleAuthFilter} 放行；
 * 其余接口过滤器强制校验会话。</p>
 */
@Tag(name = "门户-登录注册", description = "短信验证码、注册、登录、会话与改密")
@RestController
@RequestMapping("/api/v1/console/auth")
public class ConsoleAuthController {

    private static final Set<String> SCENES = Set.of("REGISTER", "LOGIN", "RESET", "BIND");

    private final SmsCodeService smsCodeService;
    private final UserAccountService userAccountService;
    private final ConsoleProperties properties;
    private final SmsProperties smsProperties;
    private final LoginRateLimitStore loginRateLimiter;
    private final ClientIpResolver clientIpResolver;

    public ConsoleAuthController(
            SmsCodeService smsCodeService,
            UserAccountService userAccountService,
            ConsoleProperties properties,
            SmsProperties smsProperties,
            LoginRateLimitStore loginRateLimiter,
            ClientIpResolver clientIpResolver) {
        this.smsCodeService = smsCodeService;
        this.userAccountService = userAccountService;
        this.properties = properties;
        this.smsProperties = smsProperties;
        this.loginRateLimiter = loginRateLimiter;
        this.clientIpResolver = clientIpResolver;
    }

    @Operation(
            summary = "探测请求来源 IP",
            description = "公开接口：接入方在自己的服务器上调用，拿到平台看到的出口 IP 与建议 CIDR，用于申请凭据时填 IP 白名单")
    @GetMapping("/client-ip")
    public ApiResponse<ClientIpView> clientIp(HttpServletRequest http) {
        String ip = clientIpResolver.resolve(http);
        return ApiResponse.ok(new ClientIpView(ip, ip.contains(":") ? ip + "/128" : ip + "/32"));
    }

    @Operation(summary = "发送短信验证码", description = "同号 60 秒一次、同 IP 每小时有上限；注册场景在 mock 通道下直接拒绝，只允许登录场景联调")
    @PostMapping("/sms/send")
    public ApiResponse<SendSmsResult> send(@Valid @RequestBody SendSmsRequest request, HttpServletRequest http) {
        String scene = request.scene().trim().toUpperCase();
        if (!SCENES.contains(scene)) {
            throw new com.faqplatform.core.exception.BizException(
                    com.faqplatform.core.exception.ErrorCode.PARAM_INVALID, "scene 只能是 REGISTER/LOGIN/RESET/BIND");
        }
        boolean mock = smsProperties.mockEnabled();
        if (mock && "REGISTER".equals(scene) && !properties.logSmsCode()) {
            // mock 发不出真短信，注册又是唯一的真实准入入口：宁可不放行，也不做"假验证"。
            // 打开了 log-sms-code 说明是本机联调或自动化测试（验证码本来就回显），此时放行注册。
            throw new com.faqplatform.core.exception.BizException(
                    com.faqplatform.core.exception.ErrorCode.USR_SMS_UNAVAILABLE, "短信通道未配置，暂时无法注册；可先使用演示账号体验");
        }
        String code = smsCodeService.send(request.phone(), scene, clientIpResolver.resolve(http));
        String devCode = (mock || properties.logSmsCode()) ? code : null;
        return ApiResponse.ok(new SendSmsResult((int) properties.smsTtl().toSeconds(), devCode, mock));
    }

    @Operation(summary = "注册并开通免费租户", description = "验证码必填；password 可空，空表示纯验证码账号")
    @PostMapping("/register")
    public ApiResponse<AuthView> register(
            @Valid @RequestBody RegisterRequest request, HttpServletRequest http, HttpServletResponse response) {
        UserAccountService.AuthResult result = userAccountService.register(
                new UserAccountService.RegisterCommand(
                        request.phone(), request.smsCode(), request.password(), request.tenantName()),
                clientIpResolver.resolve(http),
                http.getHeader(HttpHeaders.USER_AGENT));
        issueCookies(response, result.sessionToken());
        return ApiResponse.ok(AuthView.of(result));
    }

    @Operation(summary = "登录", description = "password 与 smsCode 二选一")
    @PostMapping("/login")
    public ApiResponse<AuthView> login(
            @Valid @RequestBody LoginRequest request, HttpServletRequest http, HttpServletResponse response) {
        String ip = clientIpResolver.resolve(http);
        if (!loginRateLimiter.tryAcquire(ip)) {
            throw new com.faqplatform.core.exception.BizException(
                    com.faqplatform.core.exception.ErrorCode.RATE_LIMITED, "登录尝试过于频繁，请稍后再试");
        }
        UserAccountService.AuthResult result = userAccountService.login(
                new UserAccountService.LoginCommand(request.phone(), request.password(), request.smsCode()),
                ip,
                http.getHeader(HttpHeaders.USER_AGENT));
        issueCookies(response, result.sessionToken());
        return ApiResponse.ok(AuthView.of(result));
    }

    @Operation(summary = "忘记口令重置", description = "RESET 验证码校验后设置新口令，并解除失败锁定、吊销全部会话")
    @PostMapping("/reset-password")
    public ApiResponse<Void> resetPassword(@Valid @RequestBody ResetRequest request) {
        userAccountService.resetPassword(request.phone(), request.smsCode(), request.newPassword());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "退出登录", description = "吊销当前会话并清 Cookie")
    @PostMapping("/logout")
    public ApiResponse<Void> logout(HttpServletRequest http, HttpServletResponse response) {
        userAccountService.logout(readCookie(http, properties.cookieName()));
        clearCookies(response);
        return ApiResponse.ok(null);
    }

    @Operation(summary = "当前账号与租户", description = "未登录时由过滤器返回 401")
    @GetMapping("/me")
    public ApiResponse<MeView> me(HttpServletRequest http) {
        long userId = (Long) http.getAttribute(ConsoleAuthFilter.USER_ID_ATTR);
        UserAccountService.MeResult result = userAccountService.me(userId);
        return ApiResponse.ok(new MeView(
                result.userId(),
                result.maskedPhone(),
                result.nickname(),
                result.tenantId(),
                result.tenantCode(),
                result.tenantName(),
                result.mode(),
                result.planCode(),
                result.trialEndsAt(),
                result.onboarded(),
                result.demo()));
    }

    @Operation(summary = "修改口令", description = "校验旧口令；成功后吊销全部会话，需重新登录")
    @PutMapping("/password")
    public ApiResponse<Void> changePassword(@Valid @RequestBody PasswordRequest request, HttpServletRequest http) {
        long userId = (Long) http.getAttribute(ConsoleAuthFilter.USER_ID_ATTR);
        userAccountService.changePassword(userId, request.oldPassword(), request.newPassword());
        return ApiResponse.ok(null);
    }

    private void issueCookies(HttpServletResponse response, String sessionToken) {
        String csrf = PhoneCodec.randomToken();
        response.addHeader(
                HttpHeaders.SET_COOKIE, cookie(properties.cookieName(), sessionToken, true, properties.sessionTtl()));
        response.addHeader(
                HttpHeaders.SET_COOKIE, cookie(properties.csrfCookieName(), csrf, false, properties.sessionTtl()));
    }

    private void clearCookies(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(properties.cookieName(), "", true, Duration.ZERO));
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(properties.csrfCookieName(), "", false, Duration.ZERO));
    }

    private String cookie(String name, String value, boolean httpOnly, Duration ttl) {
        return ResponseCookie.from(name, value)
                .httpOnly(httpOnly)
                .secure(properties.cookieSecure())
                .path("/")
                .sameSite("Lax")
                .maxAge(ttl)
                .build()
                .toString();
    }

    private static String readCookie(HttpServletRequest request, String name) {
        if (request.getCookies() == null) {
            return null;
        }
        for (var cookie : request.getCookies()) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    /**
     * @param ttlSeconds 验证码有效期（秒）
     * @param devCode    回显的验证码；mock 通道或 faq.console.log-sms-code=true 时有值，生产为 null
     * @param mock       是否走了 mock 短信通道；前端据此提示「测试模式」
     */
    public record SendSmsResult(int ttlSeconds, String devCode, boolean mock) {}

    /**
     * @param clientIp     平台解析出的来源 IP
     * @param suggestedCidr 归一化后的白名单写法（IPv4 补 /32，IPv6 补 /128）
     */
    public record ClientIpView(String clientIp, String suggestedCidr) {}

    /**
     * @param phone      手机号
     * @param scene      REGISTER/LOGIN/RESET/BIND
     */
    public record SendSmsRequest(
            @NotBlank(message = "手机号不能为空") @Pattern(regexp = "1[3-9]\\d{9}", message = "手机号格式不正确") String phone,
            @NotBlank(message = "scene 不能为空") String scene) {}

    /**
     * @param phone      手机号
     * @param smsCode    短信验证码
     * @param password   口令，可空
     * @param tenantName 租户名，可空
     */
    public record RegisterRequest(
            @NotBlank(message = "手机号不能为空") @Pattern(regexp = "1[3-9]\\d{9}", message = "手机号格式不正确") String phone,
            @NotBlank(message = "验证码不能为空") String smsCode,
            @Pattern(regexp = "^$|^.{8,64}$", message = "口令长度需为 8-64 位，或留空") String password,
            @Size(max = 64, message = "租户名称不能超过 64 字") String tenantName) {}

    /**
     * @param phone    手机号，或演示账号的登录名（如 demo）
     * @param password 口令
     * @param smsCode  短信验证码
     */
    public record LoginRequest(
            @NotBlank(message = "账号不能为空") @Pattern(regexp = "^[0-9a-zA-Z_]{3,32}$", message = "请输入手机号或登录名")
                    String phone,
            String password,
            String smsCode) {}

    /**
     * @param oldPassword 原口令
     * @param newPassword 新口令
     */
    public record PasswordRequest(
            @NotBlank(message = "原口令不能为空") String oldPassword,
            @NotBlank(message = "新口令不能为空") @Size(min = 8, max = 64, message = "口令长度需在 8-64 位之间") String newPassword) {}

    public record ResetRequest(
            @NotBlank(message = "手机号不能为空") @Pattern(regexp = "1[3-9]\\d{9}", message = "手机号格式不正确") String phone,
            @NotBlank(message = "验证码不能为空") String smsCode,
            @NotBlank(message = "新口令不能为空") @Size(min = 8, max = 64, message = "口令长度需在 8-64 位之间") String newPassword) {}

    /**
     * @param userId      账号 ID（字符串下发，避免 JS 精度丢失）
     * @param tenantId    租户 ID
     * @param tenantCode  租户编码
     * @param tenantName  租户名称
     * @param maskedPhone 掩码手机号
     */
    public record AuthView(
            @JsonSerialize(using = ToStringSerializer.class) Long userId,
            @JsonSerialize(using = ToStringSerializer.class) Long tenantId,
            String tenantCode,
            String tenantName,
            String maskedPhone) {

        static AuthView of(UserAccountService.AuthResult result) {
            return new AuthView(
                    result.userId(), result.tenantId(), result.tenantCode(), result.tenantName(), result.maskedPhone());
        }
    }

    /**
     * @param userId      账号 ID
     * @param maskedPhone 掩码手机号
     * @param nickname    昵称
     * @param tenantId    租户 ID
     * @param tenantCode  租户编码
     * @param tenantName  租户名称
     * @param mode        接入模式
     * @param planCode    套餐编码
     * @param trialEndsAt 试用到期时间；试用档已下线，恒为空
     * @param onboarded   引导是否完成
     * @param demo        是否演示账号（只读）
     */
    public record MeView(
            @JsonSerialize(using = ToStringSerializer.class) Long userId,
            String maskedPhone,
            String nickname,
            @JsonSerialize(using = ToStringSerializer.class) Long tenantId,
            String tenantCode,
            String tenantName,
            String mode,
            String planCode,
            Instant trialEndsAt,
            boolean onboarded,
            boolean demo) {}
}
