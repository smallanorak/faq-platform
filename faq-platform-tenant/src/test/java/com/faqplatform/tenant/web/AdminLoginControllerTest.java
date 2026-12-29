package com.faqplatform.tenant.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.web.ClientIpResolver;
import com.faqplatform.core.web.LoginAttemptLimiter;
import com.faqplatform.tenant.service.AdminTokenService;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

/**
 * 管理台账号密码登录限流：超限即拒绝且不做口令校验；限流键为「IP + 用户名摘要」，不落明文用户名。
 */
class AdminLoginControllerTest {

    private static final AdminLoginProperties PROPERTIES =
            new AdminLoginProperties(true, "admin", "correct-password", 1L, "TENANT_ADMIN", "");

    private static MockHttpServletRequest requestFrom(String ip) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(ip);
        return request;
    }

    @Test
    void login_rateLimited_throwsAndSkipsCredentialCheck() {
        AdminTokenService tokenService = mock(AdminTokenService.class);
        AdminTokenStore store = mock(AdminTokenStore.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        List<String> keys = new ArrayList<>();
        LoginAttemptLimiter limiter = key -> {
            keys.add(key);
            return false;
        };
        AdminLoginController controller = new AdminLoginController(
                PROPERTIES, tokenService, store, jdbc, limiter, new ClientIpResolver(""));

        assertThatThrownBy(() -> controller.login(
                new AdminLoginController.LoginCommand("admin", "correct-password"), requestFrom("10.1.2.3")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("频繁");
        assertThat(keys).hasSize(1);
        assertThat(keys.get(0)).startsWith("admin-login:10.1.2.3:").doesNotContain(":admin");
        verifyNoInteractions(tokenService, jdbc);
    }

    @Test
    void login_rateLimitKey_hidesPlainUsername_andWrongPasswordStillRejected() {
        AdminTokenService tokenService = mock(AdminTokenService.class);
        AdminTokenStore store = mock(AdminTokenStore.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        List<String> keys = new ArrayList<>();
        LoginAttemptLimiter limiter = key -> {
            keys.add(key);
            return true;
        };
        AdminLoginController controller = new AdminLoginController(
                PROPERTIES, tokenService, store, jdbc, limiter, new ClientIpResolver(""));

        assertThatThrownBy(() -> controller.login(
                new AdminLoginController.LoginCommand("admin", "wrong-password"), requestFrom("10.1.2.3")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("用户名或密码错误");
        assertThat(keys).hasSize(1);
        assertThat(keys.get(0)).startsWith("admin-login:10.1.2.3:").doesNotContain(":admin");
        verifyNoInteractions(tokenService, jdbc);
    }
}