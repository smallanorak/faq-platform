package com.faqplatform.account.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.faqplatform.account.config.ConsoleProperties;
import com.faqplatform.account.config.SmsProperties;
import com.faqplatform.account.crypto.PasswordHasher;
import com.faqplatform.account.crypto.PhoneCodec;
import com.faqplatform.account.service.AccountTestFactory;
import com.faqplatform.account.service.SessionService;
import com.faqplatform.account.service.SmsCodeService;
import com.faqplatform.account.service.UserAccountService;
import com.faqplatform.core.spi.SmsSender;
import com.faqplatform.core.web.ClientIpResolver;
import com.faqplatform.core.web.GlobalExceptionHandler;
import com.faqplatform.tenant.service.TenantAdminService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/**
 * 门户登录注册接口：契约（错误码/状态码）、Cookie 下发与账号视图。
 */
class ConsoleAuthControllerTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

    private final ObjectMapper json = new ObjectMapper();
    private final ConsoleProperties properties = new ConsoleProperties(
            true,
            "faq_console_session",
            "faq_console_csrf",
            Duration.ofDays(7),
            Duration.ofMinutes(10),
            Duration.ofMinutes(5),
            Duration.ofSeconds(60),
            5,
            8,
            5,
            Duration.ofMinutes(15),
            "test-pepper",
            "",
            14,
            "TRIAL",
            "FREE",
            2,
            false,
            false);

    private MockMvc mockMvc;
    private SmsCodeService smsCodeService;
    private UserAccountService userAccountService;
    private JdbcTemplate jdbc;

    /** 默认按 mock 通道装配，验证码应回显给前端弹窗。 */
    private final SmsProperties mockSms =
            new SmsProperties(true, "", "", "FAQ", "TPL-1", Duration.ofSeconds(3), false, "code", "0");

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:h2:mem:console_controller;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        this.jdbc = jdbc;
        for (String ddl : new String[] {
            "DROP TABLE IF EXISTS tenant",
            "DROP TABLE IF EXISTS plan",
            "DROP TABLE IF EXISTS user_account",
            "DROP TABLE IF EXISTS user_tenant",
            "DROP TABLE IF EXISTS user_session",
            "DROP TABLE IF EXISTS sms_code",
            "DROP TABLE IF EXISTS user_login_log",
            "CREATE TABLE tenant (id BIGINT PRIMARY KEY, code VARCHAR(64) NOT NULL UNIQUE, "
                    + "name VARCHAR(128) NOT NULL, isolation VARCHAR(16) DEFAULT 'ROW', "
                    + "status VARCHAR(16) DEFAULT 'ENABLED', mode VARCHAR(8) DEFAULT 'FAQ', "
                    + "plan_code VARCHAR(32), owner_user_id BIGINT, trial_ends_at TIMESTAMP, "
                    + "max_faq INT DEFAULT 5000, max_qps INT DEFAULT 20, daily_token_limit BIGINT DEFAULT 0, "
                    + "expire_at TIMESTAMP, onboarded TINYINT DEFAULT 0, source VARCHAR(16) DEFAULT 'SELF', "
                    + "deleted TINYINT DEFAULT 0)",
            "CREATE TABLE plan (code VARCHAR(32) PRIMARY KEY, max_faq INT, max_qps INT, "
                    + "deleted TINYINT DEFAULT 0)",
            "CREATE TABLE user_account (id BIGINT PRIMARY KEY, phone_hash CHAR(64) NOT NULL UNIQUE, "
                    + "phone_enc VARCHAR(255), phone_masked VARCHAR(20), password_hash VARCHAR(255), "
                    + "nickname VARCHAR(64), login_name VARCHAR(64), demo TINYINT DEFAULT 0, "
                    + "register_ip VARCHAR(64), status VARCHAR(16) DEFAULT 'ACTIVE', failed_count INT DEFAULT 0, "
                    + "locked_until TIMESTAMP, last_login_at TIMESTAMP, register_src VARCHAR(16), "
                    + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                    + "deleted TINYINT DEFAULT 0)",
            "CREATE TABLE user_tenant (id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, user_id BIGINT, "
                    + "tenant_id BIGINT, role VARCHAR(16), deleted TINYINT DEFAULT 0)",
            "CREATE TABLE user_session (id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, user_id BIGINT, "
                    + "tenant_id BIGINT, token_hash CHAR(64) UNIQUE, ip VARCHAR(64), user_agent VARCHAR(255), "
                    + "expires_at TIMESTAMP, last_seen_at TIMESTAMP, revoked TINYINT DEFAULT 0, "
                    + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)",
            "CREATE TABLE sms_code (id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, "
                    + "phone_hash CHAR(64), scene VARCHAR(16), code_hash CHAR(64), expires_at TIMESTAMP, "
                    + "used TINYINT DEFAULT 0, attempts INT DEFAULT 0, ip VARCHAR(64), "
                    + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)",
            "CREATE TABLE user_login_log (id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, user_id BIGINT, "
                    + "phone_masked VARCHAR(20), ip VARCHAR(64), user_agent VARCHAR(255), result VARCHAR(16), "
                    + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)"
        }) {
            jdbc.execute(ddl);
        }
        jdbc.update("INSERT INTO plan (code, max_faq, max_qps) VALUES ('FREE', 500, 5)");

        PhoneCodec phoneCodec = new PhoneCodec("test-pepper", null);
        smsCodeService = AccountTestFactory.smsCode(
                jdbc,
                properties,
                new SmsSender() {
                    @Override
                    public void send(String phone, String scene, String code) {
                        // 测试只关心返回值
                    }
                },
                phoneCodec,
                CLOCK);
        SessionService sessionService = AccountTestFactory.sessions(jdbc, properties, CLOCK);
        userAccountService = AccountTestFactory.userAccounts(
                jdbc,
                new TenantAdminService(jdbc, null),
                properties,
                new PasswordHasher(),
                phoneCodec,
                smsCodeService,
                sessionService,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                CLOCK);

        mockMvc = buildMockMvc(userAccountService, mockSms);
    }

    private MockMvc buildMockMvc(UserAccountService accounts, SmsProperties smsProperties) {
        return MockMvcBuilders.standaloneSetup(new ConsoleAuthController(
                        smsCodeService,
                        accounts,
                        properties,
                        smsProperties,
                        new com.faqplatform.account.service.LoginRateLimiter(1000),
                        new ClientIpResolver("")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(new LocalValidatorFactoryBean())
                .build();
    }

    @Test
    @DisplayName("发码：mock 通道仅允许登录等联调场景回显 devCode，注册场景直接拒绝")
    void sendCode() throws Exception {
        mockMvc.perform(post("/api/v1/console/auth/sms/send")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("phone", "13800138000", "scene", "login"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.ttlSeconds").value(300))
                .andExpect(jsonPath("$.data.mock").value(true))
                .andExpect(jsonPath("$.data.devCode").isNotEmpty());

        mockMvc.perform(post("/api/v1/console/auth/sms/send")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("phone", "13800138000", "scene", "REGISTER"))))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("USR1008"));

        mockMvc.perform(post("/api/v1/console/auth/sms/send")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("phone", "13800138000", "scene", "NOPE"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM400"));
    }

    @Test
    @DisplayName("发码：真实通道且未开 log-sms-code 时不回显验证码")
    void sendCodeHidesCodeOnRealChannel() throws Exception {
        SmsProperties realSms = new SmsProperties(
                false, "http://127.0.0.1:9/sms", "", "FAQ", "TPL-1", Duration.ofSeconds(3), false, "code", "0");
        MockMvc realMvc = buildMockMvc(userAccountService, realSms);

        realMvc.perform(post("/api/v1/console/auth/sms/send")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("phone", "13800138010", "scene", "REGISTER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mock").value(false))
                .andExpect(jsonPath("$.data.devCode").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    @DisplayName("注册：下发会话与 CSRF 双 Cookie，账号 ID 按字符串下发")
    void registerIssuesCookies() throws Exception {
        String code = smsCodeService.send("13800138000", "REGISTER", "1.1.1.1");

        mockMvc.perform(post("/api/v1/console/auth/register")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "phone", "13800138000",
                                "smsCode", code,
                                "password", "Passw0rd!",
                                "tenantName", "测试租户"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").isString())
                .andExpect(jsonPath("$.data.tenantName").value("测试租户"))
                .andExpect(jsonPath("$.data.maskedPhone").value("138****8000"))
                .andExpect(cookie().httpOnly("faq_console_session", true))
                .andExpect(cookie().exists("faq_console_csrf"));
    }

    @Test
    @DisplayName("注册：空串/省略口令可纯验证码注册，短口令仍拒绝")
    void registerAllowsEmptyPasswordOnly() throws Exception {
        String emptyCode = smsCodeService.send("13800138001", "REGISTER", "1.1.1.1");
        MvcResult emptyRegistered = mockMvc.perform(post("/api/v1/console/auth/register")
                        .contentType("application/json")
                        .content(json.writeValueAsString(
                                Map.of("phone", "13800138001", "smsCode", emptyCode, "password", ""))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").isString())
                .andReturn();
        long emptyUserId = Long.parseLong(
                com.jayway.jsonpath.JsonPath.read(emptyRegistered.getResponse().getContentAsString(), "$.data.userId"));
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
                        "SELECT password_hash FROM user_account WHERE id = ?", String.class, emptyUserId))
                .isNull();
        mockMvc.perform(post("/api/v1/console/auth/login")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("phone", "13800138001", "password", "any-password"))))
                .andExpect(status().isUnauthorized());

        String omittedCode = smsCodeService.send("13800138002", "REGISTER", "1.1.1.1");
        mockMvc.perform(post("/api/v1/console/auth/register")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("phone", "13800138002", "smsCode", omittedCode))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").isString());

        String shortCode = smsCodeService.send("13800138003", "REGISTER", "1.1.1.1");
        mockMvc.perform(post("/api/v1/console/auth/register")
                        .contentType("application/json")
                        .content(json.writeValueAsString(
                                Map.of("phone", "13800138003", "smsCode", shortCode, "password", "short"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM400"));
    }

    @Test
    @DisplayName("登录：口令错误返回 401，错误码统一为 USR1004")
    void loginRejectsBadPassword() throws Exception {
        register("13800138000", "Passw0rd!");

        mockMvc.perform(post("/api/v1/console/auth/login")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("phone", "13800138000", "password", "wrong-pass"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("USR1004"));

        mockMvc.perform(post("/api/v1/console/auth/login")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("phone", "13800138000", "password", "Passw0rd!"))))
                .andExpect(status().isOk())
                .andExpect(cookie().exists("faq_console_session"));
    }

    @Test
    @DisplayName("me / 改密 / 退出：读写当前账号")
    void mePasswordAndLogout() throws Exception {
        MvcResult registered = register("13800138000", "Passw0rd!");
        long userId = Long.parseLong(
                com.jayway.jsonpath.JsonPath.read(registered.getResponse().getContentAsString(), "$.data.userId"));

        mockMvc.perform(get("/api/v1/console/auth/me").requestAttr(ConsoleAuthFilter.USER_ID_ATTR, userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mode").value("FAQ"))
                .andExpect(jsonPath("$.data.planCode").value("FREE"))
                .andExpect(jsonPath("$.data.onboarded").value(false));

        mockMvc.perform(put("/api/v1/console/auth/password")
                        .requestAttr(ConsoleAuthFilter.USER_ID_ATTR, userId)
                        .contentType("application/json")
                        .content(json.writeValueAsString(
                                Map.of("oldPassword", "Passw0rd!", "newPassword", "NewPassw0rd!"))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/console/auth/logout").cookie(new Cookie("faq_console_session", "any")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"));
    }

    private MvcResult register(String phone, String password) throws Exception {
        String code = smsCodeService.send(phone, "REGISTER", "1.1.1.1");
        return mockMvc.perform(post("/api/v1/console/auth/register")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "phone", phone,
                                "smsCode", code,
                                "password", password,
                                "tenantName", "测试租户"))))
                .andExpect(status().isOk())
                .andReturn();
    }
}
