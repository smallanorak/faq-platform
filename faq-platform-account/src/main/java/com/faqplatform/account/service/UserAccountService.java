package com.faqplatform.account.service;

import com.faqplatform.account.config.ConsoleProperties;
import com.faqplatform.account.crypto.PasswordHasher;
import com.faqplatform.account.crypto.PhoneCodec;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.id.SnowflakeIds;
import com.faqplatform.tenant.service.TenantAdminService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 门户账号：注册（短信/密码）、登录、当前用户、改密。
 *
 * <p>注册即开通租户：账号、租户、归属关系、试用订阅在一个事务里落库，任一步失败全部回滚，
 * 避免出现"有账号没租户"的半截用户——这种用户登录后所有接口都会 400，只能人工修数据。</p>
 *
 * <p>登录失败统一返回"手机号或密码不正确"，不区分账号不存在与密码错误；连续失败按
 * {@code faq.console.login-max-failures} 锁定，锁定期内连正确口令也拒绝。</p>
 */
public class UserAccountService {

    private static final Logger log = LoggerFactory.getLogger(UserAccountService.class);

    private static final String SQL_FIND_BY_PHONE = "SELECT id, phone_masked, password_hash, nickname, status, "
            + "failed_count, locked_until FROM user_account WHERE phone_hash = ? AND deleted = 0";

    private static final String SQL_INSERT_USER = "INSERT INTO user_account "
            + "(id, phone_hash, phone_enc, phone_masked, password_hash, nickname, status, register_src) "
            + "VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE', ?)";

    private static final String SQL_INSERT_USER_TENANT =
            "INSERT INTO user_tenant (user_id, tenant_id, role) VALUES (?, ?, 'OWNER')";

    private static final String SQL_FIRST_TENANT =
            "SELECT tenant_id FROM user_tenant WHERE user_id = ? AND deleted = 0 ORDER BY id LIMIT 1";

    private static final String SQL_INSERT_LOGIN_LOG =
            "INSERT INTO user_login_log (user_id, phone_masked, ip, user_agent, result) VALUES (?, ?, ?, ?, ?)";

    private final JdbcTemplate jdbcTemplate;
    private final TenantAdminService tenantAdminService;
    private final ConsoleProperties properties;
    private final PasswordHasher passwordHasher;
    private final PhoneCodec phoneCodec;
    private final SmsCodeService smsCodeService;
    private final SessionService sessionService;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public UserAccountService(
            JdbcTemplate jdbcTemplate,
            TenantAdminService tenantAdminService,
            ConsoleProperties properties,
            PasswordHasher passwordHasher,
            PhoneCodec phoneCodec,
            SmsCodeService smsCodeService,
            SessionService sessionService,
            TransactionTemplate transactionTemplate) {
        this(
                jdbcTemplate,
                tenantAdminService,
                properties,
                passwordHasher,
                phoneCodec,
                smsCodeService,
                sessionService,
                transactionTemplate,
                Clock.systemUTC());
    }

    UserAccountService(
            JdbcTemplate jdbcTemplate,
            TenantAdminService tenantAdminService,
            ConsoleProperties properties,
            PasswordHasher passwordHasher,
            PhoneCodec phoneCodec,
            SmsCodeService smsCodeService,
            SessionService sessionService,
            TransactionTemplate transactionTemplate,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.tenantAdminService = tenantAdminService;
        this.properties = properties;
        this.passwordHasher = passwordHasher;
        this.phoneCodec = phoneCodec;
        this.smsCodeService = smsCodeService;
        this.sessionService = sessionService;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    /** 注册并开通租户，返回会话令牌（控制器写 Cookie）。 */
    public AuthResult register(RegisterCommand command, String ip, String userAgent) {
        String phone = PhoneCodec.normalize(command.phone());
        assertPhone(phone);
        String phoneHash = phoneCodec.hash(phone);
        if (findByPhoneHash(phoneHash).isPresent()) {
            throw new BizException(ErrorCode.USR_PHONE_REGISTERED);
        }
        smsCodeService.verify(phoneHash, "REGISTER", command.smsCode());

        String passwordHash = command.password() == null || command.password().isBlank()
                ? null
                : passwordHasher.hash(command.password());
        String tenantName = command.tenantName() == null || command.tenantName().isBlank()
                ? phoneCodec.mask(phone) + " 的知识库"
                : command.tenantName().trim();
        long userId = SnowflakeIds.next();

        Runnable work = () -> {
            try {
                jdbcTemplate.update(
                        SQL_INSERT_USER,
                        userId,
                        phoneHash,
                        phoneCodec.encrypt(phone),
                        phoneCodec.mask(phone),
                        passwordHash,
                        null,
                        passwordHash == null ? "SMS" : "PASSWORD");
            } catch (DuplicateKeyException ex) {
                throw new BizException(ErrorCode.USR_PHONE_REGISTERED);
            }
            PlanLimits limits = planLimits(properties.trialPlan());
            long tenantId = tenantAdminService.createSelfService(
                    "u" + userId,
                    tenantName,
                    "FAQ",
                    properties.trialPlan(),
                    userId,
                    clock.instant().plus(java.time.Duration.ofDays(properties.trialDays())),
                    limits.maxFaq(),
                    limits.maxQps());
            jdbcTemplate.update(SQL_INSERT_USER_TENANT, userId, tenantId);
        };
        if (transactionTemplate != null) {
            transactionTemplate.executeWithoutResult(status -> work.run());
        } else {
            work.run();
        }

        Long tenantId = firstTenant(userId);
        String token = sessionService.create(userId, tenantId, ip, userAgent);
        log.info("[user={}][tenant={}] 自助注册开通完成", userId, tenantId);
        return new AuthResult(userId, tenantId, "u" + userId, tenantName, phoneCodec.mask(phone), token);
    }

    public AuthResult login(LoginCommand command, String ip, String userAgent) {
        String phone = PhoneCodec.normalize(command.phone());
        assertPhone(phone);
        String phoneHash = phoneCodec.hash(phone);
        AccountRow account = findByPhoneHash(phoneHash).orElse(null);
        if (account == null) {
            writeLoginLog(null, phoneCodec.mask(phone), ip, userAgent, "BAD_CREDENTIALS");
            throw new BizException(ErrorCode.USR_BAD_CREDENTIALS);
        }
        if ("DISABLED".equals(account.status())) {
            writeLoginLog(account.id(), account.maskedPhone(), ip, userAgent, "DISABLED");
            throw new BizException(ErrorCode.USR_DISABLED);
        }
        if (account.lockedUntil() != null && account.lockedUntil().isAfter(clock.instant())) {
            writeLoginLog(account.id(), account.maskedPhone(), ip, userAgent, "LOCKED");
            throw new BizException(ErrorCode.USR_LOCKED);
        }

        boolean ok;
        if (command.password() != null && !command.password().isBlank()) {
            ok = passwordHasher.matches(command.password(), account.passwordHash());
        } else if (command.smsCode() != null && !command.smsCode().isBlank()) {
            smsCodeService.verify(phoneHash, "LOGIN", command.smsCode());
            ok = true;
        } else {
            ok = false;
        }

        if (!ok) {
            int failures = account.failedCount() + 1;
            Instant lockedUntil = failures >= properties.loginMaxFailures()
                    ? clock.instant().plus(properties.loginLockDuration())
                    : null;
            jdbcTemplate.update(
                    "UPDATE user_account SET failed_count = ?, locked_until = ? WHERE id = ?",
                    failures,
                    lockedUntil == null ? null : Timestamp.from(lockedUntil),
                    account.id());
            writeLoginLog(account.id(), account.maskedPhone(), ip, userAgent, "BAD_CREDENTIALS");
            throw new BizException(ErrorCode.USR_BAD_CREDENTIALS);
        }

        jdbcTemplate.update(
                "UPDATE user_account SET failed_count = 0, locked_until = NULL, last_login_at = ? WHERE id = ?",
                Timestamp.from(clock.instant()),
                account.id());
        Long tenantId = firstTenant(account.id());
        String token = sessionService.create(account.id(), tenantId, ip, userAgent);
        writeLoginLog(account.id(), account.maskedPhone(), ip, userAgent, "SUCCESS");
        String tenantName = tenantAdminService
                .findByOwner(account.id())
                .map(TenantAdminService.SelfServiceTenant::name)
                .orElse("我的知识库");
        return new AuthResult(account.id(), tenantId, "u" + account.id(), tenantName, account.maskedPhone(), token);
    }

    public MeResult me(long userId) {
        AccountRow account = jdbcTemplate
                .query(
                        "SELECT id, phone_masked, password_hash, nickname, status, failed_count, locked_until "
                                + "FROM user_account WHERE id = ? AND deleted = 0",
                        (rs, rowNum) -> mapAccount(rs),
                        userId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.USR_LOGIN_REQUIRED));
        Long tenantId = firstTenant(userId);
        TenantAdminService.SelfServiceTenant tenant = tenantAdminService
                .findByOwner(userId)
                .orElseThrow(() -> new BizException(ErrorCode.TENANT_MISSING, "账号未绑定租户"));
        return new MeResult(
                userId,
                account.maskedPhone(),
                account.nickname(),
                tenantId,
                tenant.code(),
                tenant.name(),
                tenant.mode(),
                tenant.planCode(),
                tenant.trialEndsAt(),
                tenant.onboarded());
    }

    /** 改密：校验旧口令后重算，并踢掉所有端；调用方需要重新登录。 */
    public void changePassword(long userId, String oldPassword, String newPassword) {
        if (newPassword == null || newPassword.length() < 8) {
            throw new BizException(ErrorCode.PARAM_INVALID, "新口令至少 8 位");
        }
        String stored = jdbcTemplate.query(
                "SELECT password_hash FROM user_account WHERE id = ? AND deleted = 0",
                rs -> rs.next() ? rs.getString(1) : null,
                userId);
        if (stored == null) {
            throw new BizException(ErrorCode.USR_CODE_INVALID, "当前账号未设置口令，请用短信验证码登录后设置");
        }
        if (!passwordHasher.matches(oldPassword, stored)) {
            throw new BizException(ErrorCode.USR_BAD_CREDENTIALS, "原口令不正确");
        }
        jdbcTemplate.update(
                "UPDATE user_account SET password_hash = ? WHERE id = ?", passwordHasher.hash(newPassword), userId);
        sessionService.revokeAll(userId);
    }

    /**
     * 忘记口令重置：验证 RESET 验证码后设置新口令，并解除失败锁定、踢掉所有会话。
     *
     * <p>账号不存在也返回验证码错误，不暴露手机号是否注册；验证码由 {@link SmsCodeService} 限次消费。</p>
     */
    public void resetPassword(String phone, String smsCode, String newPassword) {
        if (newPassword == null || newPassword.length() < 8) {
            throw new BizException(ErrorCode.PARAM_INVALID, "新口令至少 8 位");
        }
        String normalized = PhoneCodec.normalize(phone);
        assertPhone(normalized);
        String phoneHash = phoneCodec.hash(normalized);
        smsCodeService.verify(phoneHash, "RESET", smsCode);
        AccountRow account = findByPhoneHash(phoneHash).orElseThrow(() -> new BizException(ErrorCode.USR_CODE_INVALID));
        if ("DISABLED".equals(account.status())) {
            throw new BizException(ErrorCode.USR_DISABLED);
        }
        transactionTemplate.execute(status -> {
            jdbcTemplate.update(
                    "UPDATE user_account SET password_hash = ?, failed_count = 0, locked_until = NULL WHERE id = ?",
                    passwordHasher.hash(newPassword),
                    account.id());
            return null;
        });
        sessionService.revokeAll(account.id());
    }

    public void logout(String token) {
        sessionService.revoke(token);
    }

    /**
     * 试用套餐的配额。套餐表缺失或编码不存在时回落到保守默认值，
     * 保证"只跑了 V19 的精简库"也能注册成功，而不是抛 500。
     */
    private PlanLimits planLimits(String planCode) {
        try {
            List<PlanLimits> rows = jdbcTemplate.query(
                    "SELECT max_faq, max_qps FROM plan WHERE code = ? AND deleted = 0",
                    (rs, rowNum) -> new PlanLimits(rs.getInt("max_faq"), rs.getInt("max_qps")),
                    planCode);
            if (!rows.isEmpty()) {
                return rows.get(0);
            }
        } catch (RuntimeException ex) {
            log.warn("读取套餐配额失败，使用默认值：{}", ex.getMessage());
        }
        return new PlanLimits(500, 10);
    }

    private Long firstTenant(long userId) {
        Long tenantId = jdbcTemplate.query(SQL_FIRST_TENANT, rs -> rs.next() ? rs.getLong(1) : null, userId);
        if (tenantId == null) {
            throw new BizException(ErrorCode.TENANT_MISSING, "账号未绑定租户");
        }
        return tenantId;
    }

    private java.util.Optional<AccountRow> findByPhoneHash(String phoneHash) {
        return jdbcTemplate.query(SQL_FIND_BY_PHONE, (rs, rowNum) -> mapAccount(rs), phoneHash).stream()
                .findFirst();
    }

    private static AccountRow mapAccount(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp lockedUntil = rs.getTimestamp("locked_until");
        return new AccountRow(
                rs.getLong("id"),
                rs.getString("phone_masked"),
                rs.getString("password_hash"),
                rs.getString("nickname"),
                rs.getString("status"),
                rs.getInt("failed_count"),
                lockedUntil == null ? null : lockedUntil.toInstant());
    }

    private void writeLoginLog(Long userId, String maskedPhone, String ip, String userAgent, String result) {
        try {
            jdbcTemplate.update(SQL_INSERT_LOGIN_LOG, userId, maskedPhone, ip, truncate(userAgent, 255), result);
        } catch (RuntimeException ex) {
            // 登录日志失败不影响登录本身，只留痕
            log.warn("写登录日志失败：{}", ex.getMessage());
        }
    }

    private static void assertPhone(String phone) {
        if (phone == null || !phone.matches("1[3-9]\\d{9}")) {
            throw new BizException(ErrorCode.PARAM_INVALID, "手机号格式不正确");
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    /**
     * @param phone      手机号（注册/登录入参）
     * @param smsCode    短信验证码；密码注册时仍必填（防脏号）
     * @param password   口令，可为空表示纯验证码账号
     * @param tenantName 租户名，空则按手机号生成
     */
    public record RegisterCommand(String phone, String smsCode, String password, String tenantName) {}

    /**
     * @param phone    手机号
     * @param password 口令；与 smsCode 二选一
     * @param smsCode  短信验证码
     */
    public record LoginCommand(String phone, String password, String smsCode) {}

    /**
     * @param userId      账号 ID
     * @param tenantId    主租户 ID
     * @param tenantCode  租户编码
     * @param tenantName  租户名称
     * @param maskedPhone 掩码手机号
     * @param sessionToken 会话令牌，仅返回给控制器写 Cookie，不进入响应体
     */
    public record AuthResult(
            long userId,
            long tenantId,
            String tenantCode,
            String tenantName,
            String maskedPhone,
            String sessionToken) {}

    /**
     * @param userId      账号 ID
     * @param maskedPhone 掩码手机号
     * @param nickname    昵称
     * @param tenantId    租户 ID
     * @param tenantCode  租户编码
     * @param tenantName  租户名称
     * @param mode        接入模式
     * @param planCode    套餐编码
     * @param trialEndsAt 试用到期时间；非试用/无到期时间为空
     * @param onboarded   引导是否完成
     */
    public record MeResult(
            long userId,
            String maskedPhone,
            String nickname,
            long tenantId,
            String tenantCode,
            String tenantName,
            String mode,
            String planCode,
            Instant trialEndsAt,
            boolean onboarded) {}

    private record AccountRow(
            long id,
            String maskedPhone,
            String passwordHash,
            String nickname,
            String status,
            int failedCount,
            Instant lockedUntil) {}

    private record PlanLimits(int maxFaq, int maxQps) {}
}
