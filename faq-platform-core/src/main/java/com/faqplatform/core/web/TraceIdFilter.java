package com.faqplatform.core.web;

import com.faqplatform.core.context.TraceIds;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 全局链路标识过滤器：所有路径（含 /openapi、/api、/ui）都写 MDC 与响应头。
 *
 * <p>为什么不复用租户过滤器：{@code TenantContextFilter} 显式跳过 {@code /openapi/**}
 * 与 {@code /api/**}（租户身份不能信任请求头），而智能客服正好走 openapi，
 * 结果日志里 traceId 恒为空。链路标识与租户身份是两件事，必须分开。</p>
 *
 * <p>本过滤器 order 取 -100，保证排在租户、鉴权、签名过滤器之前，
 * 这样 401/403/签名失败的行也带得上 traceId。</p>
 */
public class TraceIdFilter extends OncePerRequestFilter {

    private static final String APPLIED_ATTR = TraceIdFilter.class.getName() + ".applied";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String traceId = (String) request.getAttribute(APPLIED_ATTR);
        if (traceId == null) {
            // 首次进入：解析或生成，回写响应头；async dispatch 回来时复用同一个号
            traceId = TraceIds.resolve(request.getHeader(TraceIds.HEADER));
            request.setAttribute(APPLIED_ATTR, traceId);
            response.setHeader(TraceIds.HEADER, traceId);
        }
        TraceIds.put(traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            TraceIds.clear();
        }
    }

    /**
     * 异步派发（流式响应、DeferredResult）会二次进入过滤器链，
     * 这里必须重新注入 MDC，否则回调线程的日志没有 traceId。
     */
    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }
}
