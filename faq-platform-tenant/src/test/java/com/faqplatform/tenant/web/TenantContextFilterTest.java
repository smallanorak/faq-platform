package com.faqplatform.tenant.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import jakarta.servlet.FilterChain;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * 通用租户上下文过滤器：谁写上下文、谁清理、哪些路径不信任请求头。
 */
class TenantContextFilterTest {

    private final TenantContextFilter filter =
            new TenantContextFilter(new TenantProperties("X-Tenant-Id", "X-App-Id", "X-Trace-Id"));

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        MDC.clear();
    }

    @Test
    @DisplayName("有租户头时建立上下文：链内可见，链后清理干净")
    void buildsContextAndClearsAfterChain() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/h5/ask");
        request.addHeader("X-Tenant-Id", "7");
        request.addHeader("X-App-Id", "app-a");
        request.addHeader("X-Trace-Id", "trace-1");

        AtomicReference<TenantInfo> seen = new AtomicReference<>();
        AtomicReference<String> mdcTrace = new AtomicReference<>();
        FilterChain chain = (req, res) -> {
            seen.set(TenantContext.get());
            mdcTrace.set(MDC.get("traceId"));
        };

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(seen.get()).isNotNull();
        assertThat(seen.get().tenantId()).isEqualTo(7L);
        assertThat(seen.get().appId()).isEqualTo("app-a");
        assertThat(seen.get().traceId()).isEqualTo("trace-1");
        assertThat(mdcTrace.get()).isEqualTo("trace-1");
        assertThat(TenantContext.get()).isNull();
        assertThat(MDC.get("traceId")).isNull();
    }

    @Test
    @DisplayName("缺 trace 头时自动生成，不阻断请求")
    void generatesTraceIdWhenHeaderAbsent() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/h5/ask");
        request.addHeader("X-Tenant-Id", "7");

        AtomicReference<TenantInfo> seen = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> seen.set(TenantContext.get()));

        assertThat(seen.get().traceId()).isNotBlank();
    }

    @Test
    @DisplayName("请求带 locale 时透传，缺失时回落 zh-CN")
    void resolvesLocaleWithFallback() throws Exception {
        MockHttpServletRequest withLocale = new MockHttpServletRequest("POST", "/h5/ask");
        withLocale.addHeader("X-Tenant-Id", "7");
        withLocale.addPreferredLocale(Locale.US);

        // 真实容器里 getLocale() 一般不会返回 null，这里显式构造该边界
        MockHttpServletRequest withoutLocale = new MockHttpServletRequest("POST", "/h5/ask") {
            @Override
            public Locale getLocale() {
                return null;
            }
        };
        withoutLocale.addHeader("X-Tenant-Id", "7");

        AtomicReference<String> localized = new AtomicReference<>();
        filter.doFilter(
                withLocale,
                new MockHttpServletResponse(),
                (req, res) -> localized.set(TenantContext.get().locale()));

        AtomicReference<String> fallback = new AtomicReference<>();
        filter.doFilter(
                withoutLocale,
                new MockHttpServletResponse(),
                (req, res) -> fallback.set(TenantContext.get().locale()));

        assertThat(localized.get()).isEqualTo("en-US");
        assertThat(fallback.get()).isEqualTo("zh-CN");
    }

    @Test
    @DisplayName("租户标识非数字直接拒绝，不进入业务链")
    void rejectsNonNumericTenantId() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/h5/ask");
        request.addHeader("X-Tenant-Id", "abc");

        AtomicReference<Boolean> reached = new AtomicReference<>(false);
        FilterChain chain = (req, res) -> reached.set(true);

        assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), chain))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).errorCode())
                .isEqualTo(ErrorCode.PARAM_INVALID);
        assertThat(reached.get()).isFalse();
        assertThat(TenantContext.get()).isNull();
    }

    @Test
    @DisplayName("无租户头时不建立上下文，请求照常放行")
    void passesThroughWithoutTenantHeader() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/h5/ask");

        AtomicReference<Boolean> reached = new AtomicReference<>(false);
        AtomicReference<TenantInfo> seen = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            reached.set(true);
            seen.set(TenantContext.get());
        });

        assertThat(reached.get()).isTrue();
        assertThat(seen.get()).isNull();
    }

    @Test
    @DisplayName("/openapi/** 与 /api/** 不信任请求头租户标识")
    void ignoresTenantHeaderOnTrustedBoundaryPaths() throws Exception {
        for (String uri : new String[] {"/openapi/v1/qa/ask", "/api/v1/tenant/faqs"}) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
            request.addHeader("X-Tenant-Id", "999");

            AtomicReference<TenantInfo> seen = new AtomicReference<>();
            filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> seen.set(TenantContext.get()));

            assertThat(seen.get()).as("uri=%s", uri).isNull();
        }
    }

    @Test
    @DisplayName("已有上下文时不覆盖，也不由本过滤器清理")
    void doesNotOverwriteExistingContext() throws Exception {
        TenantInfo existing = new TenantInfo(3L, "inner", "trace-inner", "zh-CN");
        TenantContext.set(existing);

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/h5/ask");
        request.addHeader("X-Tenant-Id", "7");

        AtomicReference<TenantInfo> seen = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> seen.set(TenantContext.get()));

        assertThat(seen.get()).isSameAs(existing);
        assertThat(TenantContext.get()).isSameAs(existing);
    }
}
