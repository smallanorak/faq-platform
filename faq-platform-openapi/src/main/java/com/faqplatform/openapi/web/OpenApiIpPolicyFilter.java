package com.faqplatform.openapi.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.net.IpPolicy;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.ClientIpResolver;
import com.faqplatform.core.web.ErrorCodeStatus;
import com.faqplatform.openapi.support.AppCredentialResolver;
import com.faqplatform.openapi.support.ResolvedAppCredential;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 开放接口 IP 白名单过滤器（order=18，晚于签名与限流）。
 *
 * <p>放在限流之后，被拒绝的请求也计入应用 QPS；探测接口跳过本过滤器，
 * 但仍然经过签名、nonce 与限流，便于租户在配置错误时自查出口 IP。</p>
 */
public class OpenApiIpPolicyFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(OpenApiIpPolicyFilter.class);

    private static final String PROBE_PATH = "/openapi/v1/ip-probe";

    private static final long LOG_INTERVAL_MILLIS = 60_000L;

    private final AppCredentialResolver credentialResolver;

    private final ClientIpResolver clientIpResolver;

    private final ObjectMapper objectMapper;

    private final MeterRegistry meterRegistry;

    private final Map<String, Long> lastLogAt = new ConcurrentHashMap<>();

    public OpenApiIpPolicyFilter(
            AppCredentialResolver credentialResolver,
            ClientIpResolver clientIpResolver,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry) {
        this.credentialResolver = credentialResolver;
        this.clientIpResolver = clientIpResolver;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || !uri.startsWith("/openapi/") || PROBE_PATH.equals(uri);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        TenantInfo info = TenantContext.get();
        if (info == null || info.appId() == null || info.tenantId() == null) {
            chain.doFilter(request, response);
            return;
        }
        ResolvedAppCredential credential =
                (ResolvedAppCredential) request.getAttribute(OpenApiSignatureFilter.CREDENTIAL_ATTRIBUTE);
        if (credential == null) {
            credential = credentialResolver.resolve(info.appId()).orElse(null);
        }
        if (credential == null) {
            chain.doFilter(request, response);
            return;
        }

        String clientIp = clientIpResolver.resolve(request);
        IpPolicy.Decision decision = credential.ipPolicy().evaluate(clientIp);
        if (decision == IpPolicy.Decision.ALLOW) {
            chain.doFilter(request, response);
            return;
        }

        boolean enforced = decision == IpPolicy.Decision.DENY;
        count(enforced ? "faq.openapi.ip.denied" : "faq.openapi.ip.observe_would_deny", info);
        logThrottled(info, clientIp, credential.ipPolicy().mode(), enforced);
        if (enforced) {
            writeError(response);
            return;
        }
        chain.doFilter(request, response);
    }

    private void count(String name, TenantInfo info) {
        if (meterRegistry == null) {
            return;
        }
        Counter.builder(name)
                .tag("tenant_id", String.valueOf(info.tenantId()))
                .tag("app_id", info.appId())
                .register(meterRegistry)
                .increment();
    }

    private void logThrottled(TenantInfo info, String clientIp, IpPolicy.Mode mode, boolean enforced) {
        String key = info.tenantId() + ":" + info.appId() + ":" + clientIp;
        long now = System.currentTimeMillis();
        Long previous = lastLogAt.get(key);
        if (previous != null && now - previous < LOG_INTERVAL_MILLIS) {
            return;
        }
        if (lastLogAt.size() > 4096) {
            lastLogAt.clear();
        }
        lastLogAt.put(key, now);
        log.warn(
                "event=openapi_ip_{} tenant={} app={} client_ip={} mode={} trace={}",
                enforced ? "denied" : "would_deny",
                info.tenantId(),
                info.appId(),
                clientIp,
                mode,
                info.traceId());
    }

    private void writeError(HttpServletResponse response) throws IOException {
        response.setStatus(ErrorCodeStatus.of(ErrorCode.AUTH_IP_DENIED).value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter()
                .write(objectMapper.writeValueAsString(ApiResponse.fail(ErrorCode.AUTH_IP_DENIED, "来源 IP 不在应用白名单内")));
    }
}
