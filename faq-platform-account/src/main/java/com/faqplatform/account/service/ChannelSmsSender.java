package com.faqplatform.account.service;

import com.faqplatform.account.crypto.PhoneCodec;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.spi.SmsSender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 多通道短信发送：按优先级逐条尝试，一条失败自动切下一条。
 *
 * <p>失败不吞掉——全部通道都失败时抛 {@link ErrorCode#USR_SMS_UNAVAILABLE}，
 * 让用户看到"暂时无法注册"，而不是等一个永远不来的验证码。单条通道的失败会写进
 * {@code sms_channel.fail_count} 与 {@code sms_send_log}，连续失败达到阈值后由
 * {@link SmsChannelService} 自动跳过。</p>
 *
 * <p>支持两种协议：{@code GENERIC_HTTP}（自建网关/任意 POST JSON 接口）、
 * {@code ALIYUN}（阿里云 Dysmsapi RPC 签名）。腾讯云留了位置但未实现，配置后直接报错，
 * 不会悄悄退回别的通道。</p>
 */
public class ChannelSmsSender implements SmsSender {

    private static final Logger log = LoggerFactory.getLogger(ChannelSmsSender.class);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final DateTimeFormatter ISO_UTC =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

    private final SmsChannelService channels;
    private final PhoneCodec phoneCodec;
    private final Duration timeout;
    private final HttpClient http;

    /** 单网关部署的兼容通道：通道表没有可用行时才用，保证老配置不因升级失效。 */
    private final SmsSender fallback;

    public ChannelSmsSender(SmsChannelService channels, PhoneCodec phoneCodec, Duration timeout) {
        this(channels, phoneCodec, timeout, null);
    }

    public ChannelSmsSender(SmsChannelService channels, PhoneCodec phoneCodec, Duration timeout, SmsSender fallback) {
        this.channels = channels;
        this.phoneCodec = phoneCodec;
        this.timeout = timeout == null ? Duration.ofSeconds(3) : timeout;
        this.fallback = fallback;
        this.http = HttpClient.newBuilder().connectTimeout(this.timeout).build();
    }

    @Override
    public void send(String phone, String scene, String code) {
        var candidates = channels.pickable();
        if (candidates.isEmpty()) {
            if (fallback != null) {
                fallback.send(phone, scene, code);
                return;
            }
            throw new BizException(ErrorCode.USR_SMS_UNAVAILABLE, "短信通道未配置或已熔断，请联系管理员");
        }
        String phoneHash = phoneCodec.hash(phone);
        String lastError = null;
        for (SmsChannelService.Channel channel : candidates) {
            try {
                String responseCode = dispatch(channel, phone, scene, code);
                channels.recordSuccess(channel);
                channels.writeLog(phoneHash, scene, channel, true, responseCode, null);
                log.info("短信发送成功：scene={} phone={} channel={}", scene, mask(phone), channel.name());
                return;
            } catch (RuntimeException ex) {
                lastError = ex.getMessage();
                channels.recordFailure(channel, lastError);
                channels.writeLog(phoneHash, scene, channel, false, null, lastError);
                log.warn("短信通道失败，尝试下一条：channel={} scene={} reason={}", channel.name(), scene, lastError);
            }
        }
        throw new BizException(ErrorCode.USR_SMS_UNAVAILABLE, "短信通道全部不可用：" + lastError);
    }

    @Override
    public String name() {
        return "multi-channel";
    }

    private String dispatch(SmsChannelService.Channel channel, String phone, String scene, String code) {
        return switch (channel.provider()) {
            case "GENERIC_HTTP" -> sendGeneric(channel, phone, scene, code);
            case "ALIYUN" -> sendAliyun(channel, phone, code);
            case "TENCENT" -> throw new IllegalStateException("腾讯云短信通道尚未实现，请改用 GENERIC_HTTP 或 ALIYUN");
            default -> throw new IllegalStateException("未知短信通道协议：" + channel.provider());
        };
    }

    /** 通用 HTTP 网关：POST JSON，Bearer 携带 appKey，密钥放独立请求头。 */
    private String sendGeneric(SmsChannelService.Channel channel, String phone, String scene, String code) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("phone", phone);
        payload.put("scene", scene);
        payload.put("code", code);
        payload.put("signName", channel.signName());
        payload.put("templateCode", channel.templateCode());
        if (channel.templateBody() != null) {
            payload.put("content", channel.templateBody().replace("{code}", code));
        }
        if (channel.extJson() != null) {
            payload.put("ext", channel.extJson());
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(channel.endpoint()))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body(payload), StandardCharsets.UTF_8));
        String secret = channels.secret(channel);
        if (channel.appKey() != null && !channel.appKey().isBlank()) {
            builder.header("Authorization", "Bearer " + channel.appKey());
        }
        if (secret != null && !secret.isBlank()) {
            builder.header("X-Api-Secret", secret);
        }
        HttpResponse<String> response = execute(builder.build());
        assertBusinessSuccess(response.body());
        return String.valueOf(response.statusCode());
    }

    /**
     * 阿里云 Dysmsapi（2017-05-25）SendSms：GET + RPC v1 签名（HMAC-SHA1）。
     *
     * <p>签名步骤按官方文档：参数按字典序拼 canonicalized query，StringToSign 为
     * {@code GET&%2F&<encodedQuery>}，密钥为 {@code appSecret&}。</p>
     */
    private String sendAliyun(SmsChannelService.Channel channel, String phone, String code) {
        String secret = channels.secret(channel);
        if (channel.appKey() == null || secret == null) {
            throw new IllegalStateException("阿里云通道缺少 AccessKeyId / AccessKeySecret");
        }
        String endpoint = channel.endpoint() == null || channel.endpoint().isBlank()
                ? "https://dysmsapi.aliyuncs.com"
                : channel.endpoint();
        Map<String, String> params = new TreeMap<>();
        params.put("AccessKeyId", channel.appKey());
        params.put("Action", "SendSms");
        params.put("Format", "JSON");
        params.put("PhoneNumbers", phone);
        params.put("RegionId", "cn-hangzhou");
        params.put("SignName", channel.signName() == null ? "" : channel.signName());
        params.put("SignatureMethod", "HMAC-SHA1");
        params.put("SignatureNonce", UUID.randomUUID().toString());
        params.put("SignatureVersion", "1.0");
        params.put("TemplateCode", channel.templateCode() == null ? "" : channel.templateCode());
        params.put("TemplateParam", "{\"code\":\"" + code + "\"}");
        params.put("Timestamp", ISO_UTC.format(Instant.now()));
        params.put("Version", "2017-05-25");

        StringBuilder canonical = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (canonical.length() > 0) {
                canonical.append('&');
            }
            canonical.append(percent(entry.getKey())).append('=').append(percent(entry.getValue()));
        }
        String stringToSign = "GET&%2F&" + percent(canonical.toString());
        String signature = hmacSha1Base64(secret + "&", stringToSign);
        String query = canonical + "&Signature=" + percent(signature);
        String separator = endpoint.contains("?") ? "&" : "?";
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint + separator + query))
                .timeout(timeout)
                .GET()
                .build();
        HttpResponse<String> response = execute(request);
        JsonNode root = readJson(response.body());
        if (root != null
                && root.hasNonNull("Code")
                && !"OK".equals(root.get("Code").asText())) {
            throw new IllegalStateException("阿里云短信失败 Code=" + root.get("Code").asText() + "：" + response.body());
        }
        return root == null
                ? String.valueOf(response.statusCode())
                : root.path("Code").asText("OK");
    }

    private HttpResponse<String> execute(HttpRequest request) {
        try {
            HttpResponse<String> response =
                    http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 300) {
                throw new IllegalStateException("短信网关返回 " + response.statusCode() + "：" + truncate(response.body()));
            }
            return response;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("短信网关调用被中断", interrupted);
        } catch (java.io.IOException io) {
            throw new IllegalStateException("调用短信网关失败：" + io.getMessage(), io);
        }
    }

    /**
     * 通用网关的业务码校验：HTTP 200 不代表发送成功，看 {@code success} 或 {@code code}。
     * 响应体不是 JSON 时按 HTTP 状态算成功，兼容只回 200 的简单 webhook。
     */
    private void assertBusinessSuccess(String body) {
        JsonNode root = readJson(body);
        if (root == null || !root.isObject()) {
            return;
        }
        JsonNode success = root.get("success");
        if (success != null && success.isBoolean() && !success.asBoolean()) {
            throw new IllegalStateException("短信网关业务失败：" + truncate(body));
        }
        JsonNode code = root.has("code") ? root.get("code") : root.get("Code");
        if (code != null && code.isTextual()) {
            String value = code.asText();
            if (!"0".equals(value) && !"OK".equalsIgnoreCase(value)) {
                throw new IllegalStateException("短信网关业务失败 code=" + value + "：" + truncate(body));
            }
        }
        if (code != null && code.isNumber() && code.asInt() != 0) {
            throw new IllegalStateException("短信网关业务失败 code=" + code.asInt() + "：" + truncate(body));
        }
    }

    private static JsonNode readJson(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return MAPPER.readTree(body);
        } catch (Exception notJson) {
            return null;
        }
    }

    private static String body(Object payload) {
        try {
            return MAPPER.writeValueAsString(payload);
        } catch (Exception ex) {
            throw new IllegalStateException("拼接短信请求体失败", ex);
        }
    }

    private static String percent(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~");
    }

    private static String hmacSha1Base64(String key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("短信签名计算失败", ex);
        }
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
