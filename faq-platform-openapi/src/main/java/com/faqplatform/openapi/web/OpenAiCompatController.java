package com.faqplatform.openapi.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.AnswerResult;
import com.faqplatform.core.model.AskCommand;
import com.faqplatform.core.pipeline.AnswerPipeline;
import com.faqplatform.core.tenant.ChatGate;
import com.faqplatform.openapi.config.OpenAiCompatProperties;
import com.faqplatform.openapi.support.AppCredentialResolver;
import com.faqplatform.openapi.support.ResolvedAppCredential;
import com.faqplatform.openapi.support.TenantRateLimiter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * OpenAI 兼容层：让 Dify / Coze / LangChain / OpenAI SDK 改一个 base_url 就能接。
 *
 * <p>只做协议转换，不复制问答逻辑：请求折叠成一条 {@link AskCommand} 交给
 * {@link AnswerPipeline}，召回、阈值、生成、兜底、计费口径与 {@code /qa/ask} 完全一致。</p>
 *
 * <p>鉴权用 {@code Authorization: Bearer sk-faq-<appId>.<secret>}：token 复用开放接口凭据，
 * 不新开表，轮换密钥后旧 token 立即失效。工具调用一期不支持，带 {@code tools} 直接 400。</p>
 */
@Hidden
@RestController
@RequestMapping("/v1")
@ConditionalOnProperty(prefix = "faq.openai-compat", name = "enabled", havingValue = "true")
public class OpenAiCompatController {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatController.class);

    /** token 前缀：便于日志脱敏识别，也避免把普通 Bearer 当成平台凭据。 */
    private static final String TOKEN_PREFIX = "sk-faq-";

    private static final int MAX_QUESTION_CHARS = 4000;

    private final AnswerPipeline pipeline;
    private final AppCredentialResolver credentialResolver;
    private final TenantRateLimiter rateLimiter;
    private final ChatGate chatGate;
    private final ObjectMapper objectMapper;
    private final OpenAiCompatProperties properties;
    private final ExecutorService streamExecutor;

    @Autowired
    public OpenAiCompatController(
            AnswerPipeline pipeline,
            ObjectProvider<AppCredentialResolver> credentialResolver,
            TenantRateLimiter rateLimiter,
            ObjectProvider<ChatGate> chatGate,
            ObjectMapper objectMapper,
            OpenAiCompatProperties properties) {
        this(
                pipeline,
                credentialResolver.getIfAvailable(),
                rateLimiter,
                chatGate.getIfAvailable(() -> ChatGate.ALWAYS),
                objectMapper,
                properties);
    }

    /** 直连版本：单测与最小装配用，依赖为 null 时按“未启用该能力”降级。 */
    public OpenAiCompatController(
            AnswerPipeline pipeline,
            AppCredentialResolver credentialResolver,
            TenantRateLimiter rateLimiter,
            ChatGate chatGate,
            ObjectMapper objectMapper,
            OpenAiCompatProperties properties) {
        this.pipeline = pipeline;
        this.credentialResolver = credentialResolver;
        this.rateLimiter = rateLimiter;
        this.chatGate = chatGate == null ? ChatGate.ALWAYS : chatGate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        AtomicInteger seq = new AtomicInteger();
        this.streamExecutor = new ThreadPoolExecutor(
                2,
                2,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32),
                runnable -> {
                    Thread thread = new Thread(runnable, "openai-compat-" + seq.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    @GetMapping("/models")
    public ResponseEntity<?> models(HttpServletRequest http) {
        Optional<ResolvedAppCredential> credential = authenticate(http);
        if (credential.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "authentication_error", "AUTH401", "无效或缺失的 Authorization: Bearer");
        }
        ObjectNode root = objectMapper.createObjectNode();
        root.put("object", "list");
        ArrayNode data = root.putArray("data");
        data.addObject()
                .put("id", properties.defaultModel())
                .put("object", "model")
                .put("owned_by", "faq-platform");
        return ResponseEntity.ok(root);
    }

    @PostMapping(value = "/chat/completions")
    public Object chatCompletions(@RequestBody JsonNode body, HttpServletRequest http) {
        Optional<ResolvedAppCredential> credential = authenticate(http);
        if (credential.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "authentication_error", "AUTH401", "无效或缺失的 Authorization: Bearer");
        }
        ResolvedAppCredential app = credential.get();
        if (body.has("tools") || body.has("functions")) {
            return error(
                    HttpStatus.BAD_REQUEST,
                    "invalid_request_error",
                    "TOOLS_NOT_SUPPORTED",
                    "当前平台不执行外部工具调用，请去掉 tools/functions 后重试");
        }
        JsonNode messages = body.path("messages");
        if (!messages.isArray() || messages.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request_error", "PARAM400", "messages 不能为空");
        }
        if (messages.size() > properties.maxMessages()) {
            return error(
                    HttpStatus.BAD_REQUEST,
                    "invalid_request_error",
                    "PARAM400",
                    "messages 条数超过上限 " + properties.maxMessages());
        }
        String question = lastUserContent(messages);
        if (question == null || question.isBlank()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request_error", "PARAM400", "缺少 role=user 的消息");
        }
        if (question.length() > MAX_QUESTION_CHARS) {
            return error(
                    HttpStatus.BAD_REQUEST,
                    "invalid_request_error",
                    "PARAM400",
                    "用户消息长度超过 " + MAX_QUESTION_CHARS + " 字");
        }
        if (app.tenantId() == null) {
            return error(HttpStatus.FORBIDDEN, "invalid_request_error", "TENANT400", "该凭据未绑定租户");
        }
        if (!chatGate.allowChat(app.tenantId())) {
            return error(
                    HttpStatus.FORBIDDEN,
                    "invalid_request_error",
                    "TENANT403",
                    "当前租户接入模式为 FAQ，未开放对话入口；请切换到 BOT 或 BOTH");
        }
        if (!tryAcquire(app)) {
            return error(HttpStatus.TOO_MANY_REQUESTS, "rate_limit_error", "RATE429", "请求过于频繁，请稍后重试");
        }

        String traceId = UUID.randomUUID().toString().replace("-", "");
        String sessionId = sessionOf(body, traceId);
        boolean stream = body.path("stream").asBoolean(false);
        TenantInfo info = new TenantInfo(app.tenantId(), app.appId(), traceId, "zh-CN");
        TenantContext.set(info);
        try {
            if (stream) {
                return stream(app, sessionId, question, traceId);
            }
            AnswerResult result =
                    pipeline.answer(new AskCommand(app.tenantId(), app.appId(), question, null, sessionId, traceId));
            return ResponseEntity.ok(completion(result, traceId, sessionId));
        } catch (BizException ex) {
            return error(
                    HttpStatus.valueOf(ex.errorCode() == ErrorCode.TENANT_MODE_DENIED ? 403 : 400),
                    "invalid_request_error",
                    ex.errorCode().code(),
                    ex.getMessage());
        } finally {
            TenantContext.clear();
        }
    }

    private SseEmitter stream(ResolvedAppCredential app, String sessionId, String question, String traceId) {
        SseEmitter emitter = new SseEmitter(60_000L);
        AtomicBoolean closed = new AtomicBoolean(false);
        String completionId = "chatcmpl-" + traceId;
        try {
            streamExecutor.execute(() -> {
                try {
                    sendChunk(emitter, closed, chunk(completionId, sessionId, Map.of("role", "assistant"), null));
                    StringBuilder emitted = new StringBuilder();
                    AnswerResult result = pipeline.streamAnswer(
                            new AskCommand(app.tenantId(), app.appId(), question, null, sessionId, traceId), delta -> {
                                emitted.append(delta);
                                sendChunk(
                                        emitter,
                                        closed,
                                        chunk(completionId, sessionId, Map.of("content", delta), null));
                            });
                    if (emitted.length() == 0) {
                        // 命中 FAQ 或兜底时没有增量，整段补发一次，避免客户端收到空消息
                        sendChunk(
                                emitter,
                                closed,
                                chunk(completionId, sessionId, Map.of("content", result.answer()), null));
                    }
                    sendChunk(
                            emitter,
                            closed,
                            chunk(
                                    completionId,
                                    sessionId,
                                    Map.of(),
                                    Map.of(
                                            "prompt_tokens",
                                            tokens(result, true),
                                            "completion_tokens",
                                            tokens(result, false))));
                    emitter.send(SseEmitter.event().data("[DONE]"));
                    emitter.complete();
                } catch (RuntimeException | IOException ex) {
                    log.warn("[tenant={}][trace={}] OpenAI 兼容流式失败", app.tenantId(), traceId, ex);
                    emitter.completeWithError(ex);
                }
            });
        } catch (RejectedExecutionException ex) {
            emitter.completeWithError(ex);
        }
        return emitter;
    }

    /** OpenAI 流式分片：choices[0].delta 承载增量文本，末片带 usage。 */
    private ObjectNode chunk(String id, String sessionId, Map<String, Object> delta, Map<String, Integer> usage) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("id", id);
        root.put("object", "chat.completion.chunk");
        root.put("created", Instant.now().getEpochSecond());
        root.put("model", properties.defaultModel());
        root.put("faq_session_id", sessionId);
        ObjectNode choice = root.putArray("choices").addObject();
        choice.put("index", 0);
        ObjectNode deltaNode = choice.putObject("delta");
        delta.forEach(deltaNode::putPOJO);
        if (usage == null) {
            choice.putNull("finish_reason");
        } else {
            choice.put("finish_reason", "stop");
        }
        if (usage != null) {
            ObjectNode usageNode = root.putObject("usage");
            usage.forEach(usageNode::put);
        }
        return root;
    }

    private void sendChunk(SseEmitter emitter, AtomicBoolean closed, ObjectNode payload) {
        if (closed.get()) {
            return;
        }
        try {
            emitter.send(SseEmitter.event().data(objectMapper.writeValueAsString(payload), MediaType.TEXT_PLAIN));
        } catch (IOException | IllegalStateException ex) {
            closed.set(true);
        }
    }

    /** 非流式响应：choices[0].message + usage，字段与 OpenAI 对齐。 */
    private ObjectNode completion(AnswerResult result, String traceId, String sessionId) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("id", "chatcmpl-" + traceId);
        root.put("object", "chat.completion");
        root.put("created", Instant.now().getEpochSecond());
        root.put("model", properties.defaultModel());
        root.put("faq_session_id", sessionId);
        root.put(
                "faq_source",
                result.source() == null ? "UNKNOWN" : result.source().name());
        ObjectNode choice = root.putArray("choices").addObject();
        choice.put("index", 0);
        choice.putObject("message").put("role", "assistant").put("content", result.answer());
        choice.put("finish_reason", "stop");
        ObjectNode usage = root.putObject("usage");
        int prompt = tokens(result, true);
        int completion = tokens(result, false);
        usage.put("prompt_tokens", prompt);
        usage.put("completion_tokens", completion);
        usage.put("total_tokens", prompt + completion);
        return root;
    }

    private static int tokens(AnswerResult result, boolean prompt) {
        if (result.usage() == null) {
            return 0;
        }
        Integer value = prompt ? result.usage().promptTokens() : result.usage().completionTokens();
        return value == null ? 0 : value;
    }

    /** 取最后一条 user 消息的文本；content 可能是纯文本，也可能是分段数组。 */
    private static String lastUserContent(JsonNode messages) {
        String found = null;
        for (JsonNode message : messages) {
            if (!"user".equals(message.path("role").asText())) {
                continue;
            }
            JsonNode content = message.path("content");
            if (content.isTextual()) {
                found = content.asText();
            } else if (content.isArray()) {
                StringBuilder builder = new StringBuilder();
                for (JsonNode part : content) {
                    if (part.hasNonNull("text")) {
                        builder.append(part.get("text").asText());
                    }
                }
                found = builder.toString();
            }
        }
        return found;
    }

    /** 会话标识：请求带 {@code faq_session_id} 就沿用，否则用 traceId 作为单轮会话。 */
    private static String sessionOf(JsonNode body, String traceId) {
        String supplied = body.path("faq_session_id").asText("");
        if (supplied.isBlank()) {
            return traceId;
        }
        String cleaned = supplied.replaceAll("[^A-Za-z0-9._:-]", "");
        return cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
    }

    /**
     * 解析 Bearer token 并校验密钥。token 形如 {@code sk-faq-<appId>.<secret>}。
     * 密钥用常量时间比较，避免 401 响应时间泄露前缀匹配长度。
     */
    private Optional<ResolvedAppCredential> authenticate(HttpServletRequest http) {
        if (credentialResolver == null) {
            return Optional.empty();
        }
        String header = http.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return Optional.empty();
        }
        String token = header.substring(7).trim();
        if (!token.startsWith(TOKEN_PREFIX)) {
            return Optional.empty();
        }
        String rest = token.substring(TOKEN_PREFIX.length());
        int dot = rest.indexOf('.');
        if (dot <= 0 || dot == rest.length() - 1) {
            return Optional.empty();
        }
        String appId = rest.substring(0, dot);
        String secret = rest.substring(dot + 1);
        Optional<ResolvedAppCredential> resolved = credentialResolver.resolve(appId);
        if (resolved.isEmpty() || resolved.get().appSecret() == null) {
            return Optional.empty();
        }
        return MessageDigest.isEqual(
                        secret.getBytes(StandardCharsets.UTF_8),
                        resolved.get().appSecret().getBytes(StandardCharsets.UTF_8))
                ? resolved
                : Optional.empty();
    }

    /** 限流维度与签名接口一致：应用级 QPS 优先，没配则不限流。 */
    private boolean tryAcquire(ResolvedAppCredential app) {
        if (app.maxQps() <= 0) {
            return true;
        }
        return rateLimiter.tryAcquire(app.tenantId() + ":" + app.appId(), app.maxQps());
    }

    private ResponseEntity<ObjectNode> error(HttpStatus status, String type, String code, String message) {
        ObjectNode root = objectMapper.createObjectNode();
        ObjectNode error = root.putObject("error");
        error.put("message", message);
        error.put("type", type);
        error.put("code", code);
        return ResponseEntity.status(status).body(root);
    }
}
