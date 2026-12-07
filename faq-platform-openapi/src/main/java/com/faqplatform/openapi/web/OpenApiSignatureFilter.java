package com.faqplatform.openapi.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.context.TraceIds;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.ErrorCodeStatus;
import com.faqplatform.openapi.config.OpenApiProperties;
import com.faqplatform.openapi.support.AppCredentialResolver;
import com.faqplatform.openapi.support.NonceStore;
import com.faqplatform.openapi.support.ResolvedAppCredential;
import com.faqplatform.openapi.support.SignatureVerifier;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 开放接口签名过滤器：验签 -> 时间戳校验 -> 防重放 -> 写入租户上下文。
 * <p>租户身份只取自凭据，忽略任何外部传入的租户头。</p>
 * <p>凭据来源抽象为 {@link AppCredentialResolver}：默认实现「表优先、配置兜底」，
 * 过滤器本身不感知凭据存在哪，便于单测与后续换成配置中心。</p>
 */
public class OpenApiSignatureFilter extends OncePerRequestFilter {

    /** 后续过滤器复用已验签的凭据，避免二次解析期间缓存失效导致策略状态不确定。 */
    static final String CREDENTIAL_ATTRIBUTE = OpenApiSignatureFilter.class.getName() + ".credential";

    private static final String TRACE_KEY = "traceId";

    private final OpenApiProperties properties;

    private final AppCredentialResolver credentialResolver;

    private final NonceStore nonceStore;

    private final TenantGuard tenantGuard;

    private final ObjectMapper objectMapper;

    public OpenApiSignatureFilter(
            OpenApiProperties properties,
            AppCredentialResolver credentialResolver,
            NonceStore nonceStore,
            TenantGuard tenantGuard,
            ObjectMapper objectMapper) {
        this.properties = properties;
        this.credentialResolver = credentialResolver;
        this.nonceStore = nonceStore;
        this.tenantGuard = tenantGuard;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || !uri.startsWith("/openapi/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        CachedBodyRequestWrapper wrapped;
        try {
            wrapped = new CachedBodyRequestWrapper(request);
        } catch (CachedBodyRequestWrapper.BodyTooLargeException ex) {
            // 这是鉴权前的资源保护：宁可 413 也不要让超大 body 进堆
            writeError(response, 413, ErrorCode.PAYLOAD_TOO_LARGE, "请求体超过 " + (ex.maxBodyBytes() / 1024) + "KB 上限");
            return;
        }

        String appId = wrapped.getHeader(properties.appHeader());
        String timestamp = wrapped.getHeader(properties.timestampHeader());
        String nonce = wrapped.getHeader(properties.nonceHeader());
        String signature = wrapped.getHeader(properties.signatureHeader());
        if (!StringUtils.hasText(appId)
                || !StringUtils.hasText(timestamp)
                || !StringUtils.hasText(nonce)
                || !StringUtils.hasText(signature)) {
            writeError(response, ErrorCode.AUTH_SIGN_INVALID, "缺少签名请求头");
            return;
        }

        long requestTime;
        try {
            requestTime = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException ex) {
            writeError(response, ErrorCode.AUTH_SIGN_INVALID, "时间戳格式非法");
            return;
        }
        long now = System.currentTimeMillis();
        if (Math.abs(now - toEpochMillis(requestTime)) > properties.timestampToleranceSeconds() * 1000L) {
            writeError(response, ErrorCode.AUTH_TIMESTAMP_EXPIRED, ErrorCode.AUTH_TIMESTAMP_EXPIRED.message());
            return;
        }

        ResolvedAppCredential credential =
                credentialResolver.resolve(appId.trim()).orElse(null);
        if (credential == null) {
            writeError(response, ErrorCode.AUTH_SIGN_INVALID, "应用不存在或未启用");
            return;
        }
        if (!StringUtils.hasText(credential.appSecret())) {
            writeError(response, ErrorCode.AUTH_SIGN_INVALID, "应用未配置签名密钥");
            return;
        }
        wrapped.setAttribute(CREDENTIAL_ATTRIBUTE, credential);

        String expected = SignatureVerifier.sign(
                credential.appSecret(),
                appId.trim(),
                wrapped.getMethod(),
                wrapped.getRequestURI(),
                timestamp.trim(),
                nonce.trim(),
                wrapped.bodyAsString());
        if (!SignatureVerifier.matches(expected, signature)) {
            writeError(response, ErrorCode.AUTH_SIGN_INVALID, ErrorCode.AUTH_SIGN_INVALID.message());
            return;
        }

        // 命名空间由 NonceStore 负责（RedisNonceStore 加 faq:nonce: 前缀），这里只给业务维度
        boolean firstUse = nonceStore.tryConsume(appId.trim() + ":" + nonce.trim(), properties.nonceTtl());
        if (!firstUse) {
            writeError(response, ErrorCode.AUTH_NONCE_REPLAY, ErrorCode.AUTH_NONCE_REPLAY.message());
            return;
        }

        if (tenantGuard != null) {
            try {
                tenantGuard.requireActive(credential.tenantId());
            } catch (BizException ex) {
                writeError(response, ex.errorCode(), ex.getMessage());
                return;
            }
        }

        TenantInfo previous = TenantContext.get();
        String traceId = TraceIds.currentOrHeader(wrapped.getHeader(TraceIds.HEADER));
        Locale locale = wrapped.getLocale();
        TenantContext.set(new TenantInfo(
                credential.tenantId(), credential.appId(), traceId, locale == null ? "zh-CN" : locale.toLanguageTag()));
        TraceIds.put(traceId);
        try {
            chain.doFilter(wrapped, response);
        } finally {
            MDC.remove(TRACE_KEY);
            TenantContext.clear();
        }
    }

    /**
     * 时间戳单位兼容：10 位按秒、13 位按毫秒。
     * <p>签名串里用的始终是原始字符串，换算只影响时效判断，不改变签名规则。</p>
     */
    static long toEpochMillis(long raw) {
        return raw < 100_000_000_000L ? raw * 1000L : raw;
    }

    private void writeError(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        writeError(response, ErrorCodeStatus.of(code).value(), code, message);
    }

    private void writeError(HttpServletResponse response, int status, ErrorCode code, String message)
            throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(ApiResponse.fail(code, message)));
    }
}
