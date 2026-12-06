package com.faqplatform.account.service;

import com.faqplatform.account.config.ConsoleProperties;
import com.faqplatform.account.crypto.PasswordHasher;
import com.faqplatform.account.crypto.PhoneCodec;
import com.faqplatform.core.spi.SmsSender;
import com.faqplatform.tenant.service.TenantAdminService;
import java.time.Clock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 测试用装配入口：把可注入 Clock 的构造器暴露给 web 包下的测试，生产 API 不因此放宽。
 */
public final class AccountTestFactory {

    private AccountTestFactory() {}

    public static SmsCodeService smsCode(
            JdbcTemplate jdbc, ConsoleProperties properties, SmsSender sender, PhoneCodec codec, Clock clock) {
        return new SmsCodeService(jdbc, properties, sender, codec, clock);
    }

    public static SessionService sessions(JdbcTemplate jdbc, ConsoleProperties properties, Clock clock) {
        return new SessionService(jdbc, properties, clock);
    }

    public static UserAccountService userAccounts(
            JdbcTemplate jdbc,
            TenantAdminService tenantAdminService,
            ConsoleProperties properties,
            PasswordHasher hasher,
            PhoneCodec codec,
            SmsCodeService smsCode,
            SessionService sessions,
            TransactionTemplate transactionTemplate,
            Clock clock) {
        return new UserAccountService(
                jdbc, tenantAdminService, properties, hasher, codec, smsCode, sessions, transactionTemplate, clock);
    }
}
