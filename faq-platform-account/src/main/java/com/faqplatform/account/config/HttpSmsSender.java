package com.faqplatform.account.config;

import com.faqplatform.core.spi.SmsSender;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 真实短信通道：把验证码 POST 给配置的 HTTP 网关。
 *
 * <p>不绑定具体厂商，网关负责签名、模板与重试；本类只约定 JSON 字段，
 * 换阿里云/腾讯云时写一个适配层即可。非 2xx 直接抛异常，让发送方把失败暴露出来，
 * 而不是用户等不到码、日志却显示成功。</p>
 */
public class HttpSmsSender implements SmsSender {

    private static final Logger log = LoggerFactory.getLogger(HttpSmsSender.class);

    private final SmsProperties properties;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http;

    public HttpSmsSender(SmsProperties properties) {
        this.properties = properties;
        this.http = HttpClient.newBuilder()
                .connectTimeout(properties.timeout())
                .build();
    }

    @Override
    public void send(String phone, String scene, String code) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("phone", phone);
        payload.put("scene", scene);
        payload.put("code", code);
        payload.put("signName", properties.signName());
        payload.put("templateCode", properties.templateCode());
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(properties.url()))
                    .timeout(properties.timeout())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            mapper.writeValueAsString(payload), StandardCharsets.UTF_8));
            if (properties.token() != null && !properties.token().isBlank()) {
                builder.header("Authorization", "Bearer " + properties.token());
            }
            HttpResponse<String> response =
                    http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 300) {
                throw new IllegalStateException("短信网关返回 " + response.statusCode() + "：" + truncate(response.body()));
            }
            log.info("短信已提交：scene={} phone={} status={}", scene, mask(phone), response.statusCode());
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("调用短信网关失败：" + e.getMessage(), e);
        }
    }

    @Override
    public String name() {
        return "http";
    }

    private static String mask(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private static String truncate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() <= 200 ? body : body.substring(0, 200);
    }
}
