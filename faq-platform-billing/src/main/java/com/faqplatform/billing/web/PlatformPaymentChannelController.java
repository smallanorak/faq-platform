package com.faqplatform.billing.web;

import com.faqplatform.billing.service.PaymentChannelConfigService;
import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台运营维护微信/支付宝商户配置。
 *
 * <p>密钥只进不出：保存时可传明文，读取只回 {@code ******}；证书只存路径，
 * 实际文件由部署卷挂载。{@code PlatformAuthFilter} 已覆盖 {@code /api/v1/platform/*}。</p>
 */
@RestController
@RequestMapping("/api/v1/platform/payment-channel")
@Tag(name = "platform-支付配置", description = "微信/支付宝商户号、证书与密钥（只写不读）")
public class PlatformPaymentChannelController {

    private final PaymentChannelConfigService service;

    public PlatformPaymentChannelController(PaymentChannelConfigService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "通道配置列表", description = "密钥只回掩码；按 channel/env 排序")
    public ApiResponse<List<PaymentChannelConfigService.ChannelView>> list() {
        return ApiResponse.ok(service.list());
    }

    @PutMapping
    @Operation(summary = "保存通道配置", description = "按 channel+env 覆盖；apiKey 留空表示沿用旧密文")
    public ApiResponse<PaymentChannelConfigService.ChannelView> save(@RequestBody SaveRequest request) {
        if (request.channel() == null || request.channel().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "channel 不能为空");
        }
        if (request.merchantId() == null || request.merchantId().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "商户号不能为空");
        }
        Long operator = TenantContext.get() == null
                ? null
                : parseLong(TenantContext.get().appId());
        return ApiResponse.ok(service.save(
                new PaymentChannelConfigService.SaveCommand(
                        request.channel(),
                        request.env(),
                        request.merchantId(),
                        request.appId(),
                        request.notifyUrl(),
                        request.gatewayUrl(),
                        request.apiKey(),
                        request.certPath(),
                        request.serialNo(),
                        request.privateKeyPath(),
                        request.platformCertPath(),
                        Boolean.TRUE.equals(request.enabled()),
                        request.remark()),
                operator));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "删除通道配置", description = "软删并停用；已下单的订单不受影响")
    public ApiResponse<Void> delete(@PathVariable long id) {
        Long operator = TenantContext.get() == null
                ? null
                : parseLong(TenantContext.get().appId());
        service.delete(id, operator);
        return ApiResponse.ok(null);
    }

    private static Long parseLong(String value) {
        try {
            return value == null ? null : Long.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * @param apiKey 明文密钥，可空；空表示沿用已存密文
     * @param env    SANDBOX/PROD，空按 SANDBOX
     */
    public record SaveRequest(
            String channel,
            String env,
            String merchantId,
            String appId,
            String notifyUrl,
            String gatewayUrl,
            String apiKey,
            String certPath,
            String serialNo,
            String privateKeyPath,
            String platformCertPath,
            Boolean enabled,
            String remark) {}
}
