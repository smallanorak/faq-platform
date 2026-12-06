package com.faqplatform.account.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 门户 controller 共用的会话取值：租户只从 {@link TenantContext} 取，账号只从过滤器写入的请求属性取。
 */
final class ConsolePrincipal {

    private ConsolePrincipal() {}

    static long tenantId() {
        TenantInfo info = TenantContext.get();
        if (info == null || info.tenantId() == null) {
            throw new BizException(ErrorCode.TENANT_MISSING);
        }
        return info.tenantId();
    }

    static long userId(HttpServletRequest request) {
        Object value = request.getAttribute(ConsoleAuthFilter.USER_ID_ATTR);
        if (value instanceof Long userId) {
            return userId;
        }
        throw new BizException(ErrorCode.USR_LOGIN_REQUIRED);
    }

    static String operator(long userId) {
        return "user:" + userId;
    }
}
