package com.faqplatform.openapi.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.net.IpPolicy;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.ClientIpResolver;
import com.faqplatform.openapi.config.OpenApiProperties;
import com.faqplatform.openapi.support.AppCredentialResolver;
import com.faqplatform.openapi.support.ResolvedAppCredential;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 业务服务器出口 IP 探测：请求需要签名，但跳过 IP 白名单拦截。
 *
 * <p>控制台看到的是管理员浏览器 IP，不能用于配置。租户应在实际调用 FAQ Platform
 * 的业务服务器上执行本接口，拿到真实出口 IP 和策略判定。</p>
 */
@Tag(name = "开放接口-IP 探测", description = "查询业务服务器出口 IP 与当前策略判定")
@RestController
@RequestMapping("/openapi/v1")
public class OpenApiIpProbeController {

    private final AppCredentialResolver credentialResolver;

    private final ClientIpResolver clientIpResolver;

    @Autowired
    public OpenApiIpProbeController(
            ObjectProvider<AppCredentialResolver> resolverProvider,
            OpenApiProperties properties,
            ClientIpResolver clientIpResolver) {
        this.credentialResolver = resolverProvider.getIfAvailable(
                () -> appId -> properties.find(appId).map(ResolvedAppCredential::fromConfig));
        this.clientIpResolver = clientIpResolver;
    }

    OpenApiIpProbeController(AppCredentialResolver credentialResolver, ClientIpResolver clientIpResolver) {
        this.credentialResolver = credentialResolver;
        this.clientIpResolver = clientIpResolver;
    }

    @Operation(summary = "探测当前调用来源 IP", description = "需要正常签名；返回客户端 IP、策略模式和是否会放行")
    @GetMapping("/ip-probe")
    public ApiResponse<IpProbeResponse> probe(HttpServletRequest request) {
        TenantInfo info = TenantContext.get();
        if (info == null || info.appId() == null || info.tenantId() == null) {
            throw new BizException(ErrorCode.AUTH_SIGN_INVALID);
        }
        ResolvedAppCredential credential = credentialResolver
                .resolve(info.appId())
                .orElseThrow(() -> new BizException(ErrorCode.AUTH_SIGN_INVALID));
        String clientIp = clientIpResolver.resolve(request);
        IpPolicy policy = credential.ipPolicy();
        IpPolicy.Decision decision = policy.evaluate(clientIp);
        return ApiResponse.ok(new IpProbeResponse(
                clientIp,
                policy.mode().name(),
                decision == IpPolicy.Decision.ALLOW,
                policy.matches(clientIp).orElse(null)));
    }

    public record IpProbeResponse(String clientIp, String mode, boolean wouldAllow, String matchedCidr) {}
}
