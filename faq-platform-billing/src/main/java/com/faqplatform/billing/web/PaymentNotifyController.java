package com.faqplatform.billing.web;

import com.faqplatform.billing.service.PaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 支付渠道回调。公开端点，不做登录鉴权，安全性完全依赖各通道的验签。
 *
 * <p>返回体按通道约定：微信/支付宝要纯文本 success，沙箱返回 SUCCESS。处理失败必须返回非成功文案，
 * 渠道才会重试——所以这里不用统一 {@code ApiResponse} 包装。</p>
 */
@RestController
@RequestMapping("/api/v1/pay/notify")
@Tag(name = "payment-支付回调", description = "微信/支付宝/沙箱回调入口，公开访问")
public class PaymentNotifyController {

    private static final Logger log = LoggerFactory.getLogger(PaymentNotifyController.class);

    private final PaymentService paymentService;

    public PaymentNotifyController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping(
            value = "/{channel}",
            consumes = {
                MediaType.APPLICATION_JSON_VALUE,
                MediaType.APPLICATION_FORM_URLENCODED_VALUE,
                MediaType.ALL_VALUE
            })
    @Operation(summary = "支付结果回调", description = "验签通过且金额一致时置订单 PAID 并入账；重复回调幂等")
    public String notify(
            @PathVariable String channel,
            @RequestBody(required = false) String body,
            HttpServletRequest request,
            HttpServletResponse response) {
        if ("MOCK".equalsIgnoreCase(channel)) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return "FAIL";
        }
        Map<String, String> headers = new LinkedHashMap<>();
        Collections.list(request.getHeaderNames())
                .forEach(name -> headers.put(name.toLowerCase(), request.getHeader(name)));
        boolean ok;
        try {
            ok = paymentService.notify(channel.toUpperCase(), headers, body);
        } catch (RuntimeException e) {
            log.error("支付回调处理异常 channel={}", channel, e);
            ok = false;
        }
        if ("MOCK".equalsIgnoreCase(channel)) {
            return ok ? "SUCCESS" : "FAIL";
        }
        return ok ? "success" : "fail";
    }
}
