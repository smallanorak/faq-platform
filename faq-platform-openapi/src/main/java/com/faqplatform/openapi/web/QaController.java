package com.faqplatform.openapi.web;

import com.faqplatform.core.billing.UsageMeterPort;
import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.context.TraceIds;
import com.faqplatform.core.event.AnswerCompletedEvent;
import com.faqplatform.core.event.FeedbackEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.AnswerResult;
import com.faqplatform.core.model.AskCommand;
import com.faqplatform.core.pipeline.AnswerPipeline;
import com.faqplatform.core.tenant.ChatGate;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.openapi.support.IdempotencyStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 对外开放问答接口。租户上下文由签名过滤器写入，Controller 不再解析任何租户参数。
 *
 * <p>{@code /qa/ask} 与 {@code /qa/feedback} 都支持 {@code Idempotency-Key}，键空间按
 * {@code appId:endpoint:key} 隔离：同一串键在提问与反馈之间互不占位。</p>
 */
@Tag(name = "开放接口", description = "签名鉴权的问答与反馈")
@SecurityRequirement(name = "app-signature")
@RestController
@RequestMapping("/openapi/v1")
public class QaController {

    /** 幂等键的合法形状：可打印 ASCII 子集，1–64 位，便于直接落 Redis key。 */
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    private static final Logger log = LoggerFactory.getLogger(QaController.class);

    /** 响应头：本次是否命中幂等回放。 */
    private static final String REPLAY_HEADER = "Idempotent-Replay";

    /** 流式连接的最长存活时间。超过后由容器关闭，避免模型卡死时连接悬挂。 */
    private static final long STREAM_TIMEOUT_MS = 60_000L;

    private final AnswerPipeline pipeline;
    private final ApplicationEventPublisher eventPublisher;
    private final IdempotencyStore idempotencyStore;
    private final ObjectMapper objectMapper;
    /** 计费计量端口；未启用计费模块时为 null，问答保持可用。 */
    private final UsageMeterPort usageMeter;

    private final Duration idempotencyTtl;
    /** 对话入口闸门；未装配租户模块时按放行处理。 */
    private final ChatGate chatGate;
    /** 流式生成专用线程池：不能用请求线程，否则 SseEmitter 返回后无法继续写。 */
    private final ExecutorService streamExecutor;

    public QaController(
            AnswerPipeline pipeline,
            ApplicationEventPublisher eventPublisher,
            IdempotencyStore idempotencyStore,
            ObjectMapper objectMapper,
            ObjectProvider<UsageMeterPort> usageMeterProvider,
            @Value("${faq.openapi.idempotency-ttl:24h}") Duration idempotencyTtl,
            @Value("${faq.openapi.stream-threads:4}") int streamThreads,
            @Value("${faq.openapi.stream-queue:64}") int streamQueue) {
        this(
                pipeline,
                eventPublisher,
                idempotencyStore,
                objectMapper,
                usageMeterProvider,
                idempotencyTtl,
                streamThreads,
                streamQueue,
                null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public QaController(
            AnswerPipeline pipeline,
            ApplicationEventPublisher eventPublisher,
            IdempotencyStore idempotencyStore,
            ObjectMapper objectMapper,
            ObjectProvider<UsageMeterPort> usageMeterProvider,
            @Value("${faq.openapi.idempotency-ttl:24h}") Duration idempotencyTtl,
            @Value("${faq.openapi.stream-threads:4}") int streamThreads,
            @Value("${faq.openapi.stream-queue:64}") int streamQueue,
            ObjectProvider<ChatGate> chatGateProvider) {
        this.pipeline = pipeline;
        this.eventPublisher = eventPublisher;
        this.idempotencyStore = idempotencyStore;
        this.objectMapper = objectMapper;
        this.usageMeter = usageMeterProvider == null ? null : usageMeterProvider.getIfAvailable();
        this.idempotencyTtl = idempotencyTtl;
        this.chatGate =
                chatGateProvider == null ? ChatGate.ALWAYS : chatGateProvider.getIfAvailable(() -> ChatGate.ALWAYS);
        AtomicInteger seq = new AtomicInteger();
        // 有界队列 + 拒绝策略：模型变慢时排队会无限增长，最终先到的请求在 60s 超时后拿到空响应。
        // 队列满直接拒绝，调用方收到明确的 busy 事件，可以退避重试或走普通问答接口。
        this.streamExecutor = new ThreadPoolExecutor(
                Math.max(1, streamThreads),
                Math.max(1, streamThreads),
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(Math.max(1, streamQueue)),
                runnable -> {
                    Thread thread = new Thread(runnable, "qa-stream-" + seq.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    @PreDestroy
    public void shutdown() {
        streamExecutor.shutdownNow();
    }

    @Operation(
            summary = "问答（HMAC-SHA256 签名 + 可选幂等）",
            description = "签名串六段：appId\\nPOST\\n/openapi/v1/qa/ask\\ntimestamp\\nnonce\\nbody，"
                    + "HMAC-SHA256 后转小写十六进制放 X-Signature。四个签名头每次都变，Swagger 里逐次填写。"
                    + "带 Idempotency-Key 时同一 key 只处理一次：重复请求直接回放首次结果并带响应头 "
                    + "Idempotent-Replay: true；首次仍在处理中返回 409；结果保留 24 小时。"
                    + "注意幂等键与签名 nonce 是两件事：客户端重试要换 nonce，但必须复用同一个 Idempotency-Key。")
    @Parameters({
        @Parameter(name = "X-App-Id", in = ParameterIn.HEADER, required = true, description = "应用标识，平台端签发"),
        @Parameter(
                name = "X-Timestamp",
                in = ParameterIn.HEADER,
                required = true,
                description = "秒（10 位）或毫秒（13 位）Unix 时间戳，容差 ±300s"),
        @Parameter(
                name = "X-Nonce",
                in = ParameterIn.HEADER,
                required = true,
                description = "一次性随机串，重试必须换新值，5 分钟内不可重复"),
        @Parameter(
                name = "X-Signature",
                in = ParameterIn.HEADER,
                required = true,
                description = "按六段签名串计算的 HMAC-SHA256 小写十六进制"),
        @Parameter(
                name = "Idempotency-Key",
                in = ParameterIn.HEADER,
                required = false,
                description = "幂等键，1–64 位 [A-Za-z0-9._:-]；同 key 重复请求只处理一次，结果保留 24 小时")
    })
    @PostMapping("/qa/ask")
    public ApiResponse<AnswerResult> ask(
            @Valid @RequestBody AskRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletResponse response) {
        TenantInfo info = requireTenant();
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            response.setHeader(REPLAY_HEADER, "false");
            return ApiResponse.ok(answer(info, request));
        }
        String key = idempotencyKey(info, idempotencyKey, "ask");
        if (!idempotencyStore.tryLock(key, idempotencyTtl)) {
            return idempotencyStore
                    .result(key)
                    .map(json -> replay(json, response))
                    .orElseThrow(() -> new BizException(ErrorCode.IDEMPOTENT_IN_PROGRESS));
        }
        AnswerResult result;
        try {
            result = answer(info, request);
        } catch (RuntimeException ex) {
            // 处理失败要放开占位，否则客户端改什么都拿不到结果，只能等 24 小时过期
            idempotencyStore.release(key);
            throw ex;
        }
        idempotencyStore.complete(key, serialize(result), idempotencyTtl);
        response.setHeader(REPLAY_HEADER, "false");
        return ApiResponse.ok(result);
    }

    @Operation(
            summary = "多轮对话（受租户接入模式约束）",
            description = "签名规则与 /qa/ask 相同，签名串第三段为 /openapi/v1/qa/chat。"
                    + "sessionId 必填，服务端按 tenantId + sessionId 取落库历史，客户端不必重传上下文。"
                    + "租户接入模式为 FAQ 时返回 403 TENANT403；BOT / BOTH 开放。"
                    + "响应在问答结果外带回 sessionId，字段结构与 /qa/ask 的 data 一致。")
    @Parameters({
        @Parameter(name = "X-App-Id", in = ParameterIn.HEADER, required = true, description = "应用标识，平台端签发"),
        @Parameter(
                name = "X-Timestamp",
                in = ParameterIn.HEADER,
                required = true,
                description = "秒或毫秒 Unix 时间戳，容差 ±300s"),
        @Parameter(name = "X-Nonce", in = ParameterIn.HEADER, required = true, description = "一次性随机串，重试必须换新值"),
        @Parameter(
                name = "X-Signature",
                in = ParameterIn.HEADER,
                required = true,
                description = "按六段签名串计算的 HMAC-SHA256")
    })
    @PostMapping("/qa/chat")
    public ApiResponse<ChatResponse> chat(@Valid @RequestBody ChatRequest request) {
        TenantInfo info = requireTenant();
        requireChatAllowed(info);
        AnswerResult result = answer(info, request.question(), request.topK(), request.sessionId());
        return ApiResponse.ok(new ChatResponse(request.sessionId(), result));
    }

    @Operation(
            summary = "流式多轮对话（SSE）",
            description = "与 /qa/chat 同参数、同模式约束，签名串第三段为 /openapi/v1/qa/chat/stream。"
                    + "事件序列 start → delta… → done，done 的载荷为 ChatResponse（含 sessionId）。")
    @Parameters({
        @Parameter(name = "X-App-Id", in = ParameterIn.HEADER, required = true, description = "应用标识"),
        @Parameter(name = "X-Timestamp", in = ParameterIn.HEADER, required = true, description = "Unix 时间戳，容差 ±300s"),
        @Parameter(name = "X-Nonce", in = ParameterIn.HEADER, required = true, description = "一次性随机串"),
        @Parameter(name = "X-Signature", in = ParameterIn.HEADER, required = true, description = "HMAC-SHA256 签名")
    })
    @PostMapping(value = "/qa/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@Valid @RequestBody ChatRequest request) {
        TenantInfo info = requireTenant();
        requireChatAllowed(info);
        return streamAnswer(info, request.question(), request.topK(), request.sessionId(), true);
    }

    /** 对话闸门：FAQ 模式只做召回问答，不把平台当聊天机器人挂出去。 */
    private void requireChatAllowed(TenantInfo info) {
        if (!chatGate.allowChat(info.tenantId())) {
            throw new BizException(ErrorCode.TENANT_MODE_DENIED, "当前租户接入模式为 FAQ，未开放对话入口；请在门户切换到 BOT 或 BOTH");
        }
    }

    @Operation(
            summary = "流式问答（SSE）",
            description = "签名规则与 /qa/ask 相同，签名串第三段为 /openapi/v1/qa/ask/stream。"
                    + "返回 text/event-stream，依次推送 start（traceId）、若干 delta（增量文本）、"
                    + "done（完整结果，含 source/traceId/costMs/suggestion/hits）。"
                    + "响应不签名，客户端不要等待 X-Signature。"
                    + "直接命中 FAQ 或走兜底时只有一个 delta（整段答案）；只有 GENERATED 才会有多个增量。"
                    + "本接口不支持 Idempotency-Key：流式响应无法回放，重试请用普通问答接口。")
    @Parameters({
        @Parameter(name = "X-App-Id", in = ParameterIn.HEADER, required = true, description = "应用标识"),
        @Parameter(name = "X-Timestamp", in = ParameterIn.HEADER, required = true, description = "Unix 时间戳，容差 ±300s"),
        @Parameter(name = "X-Nonce", in = ParameterIn.HEADER, required = true, description = "一次性随机串"),
        @Parameter(name = "X-Signature", in = ParameterIn.HEADER, required = true, description = "HMAC-SHA256 签名")
    })
    @PostMapping(value = "/qa/ask/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter askStream(@Valid @RequestBody AskRequest request) {
        return streamAnswer(requireTenant(), request.question(), request.topK(), request.sessionId(), false);
    }

    /** 流式问答与流式对话共用：事件序列与计费口径完全一致，只有入口路径与模式校验不同。 */
    private SseEmitter streamAnswer(
            TenantInfo info, String question, Integer topK, String sessionId, boolean chatMode) {
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        AtomicBoolean closed = new AtomicBoolean(false);
        try {
            // 线程池线程名是 qa-stream-N，与请求线程不同：提交时捕获 MDC，任务内注入、结束后清理，
            // 否则流式过程中的日志行 traceId 恒为空，排查靠猜
            String traceId = info.traceId();
            streamExecutor.execute(() -> {
                TraceIds.put(traceId);
                StringBuilder emitted = new StringBuilder();
                try {
                    try {
                        rejectIfNotReserved(info);
                    } catch (BizException quota) {
                        send(emitter, closed, "error",
                                Map.of("code", quota.errorCode().name(), "message", quota.getMessage()));
                        emitter.complete();
                        return;
                    }
                    send(emitter, closed, "start", Map.of("traceId", info.traceId()));
                    AnswerResult result = pipeline.streamAnswer(
                            new AskCommand(info.tenantId(), info.appId(), question, topK, sessionId, info.traceId()),
                            delta -> {
                                emitted.append(delta);
                                send(emitter, closed, "delta", Map.of("text", delta));
                            });
                    if (emitted.length() == 0) {
                        // 命中 FAQ 或走兜底：没有增量，整段补发一次
                        send(emitter, closed, "delta", Map.of("text", result.answer()));
                    }
                    recordUsage(info, result);
                    send(emitter, closed, "done", chatMode ? new ChatResponse(sessionId, result) : result);
                    eventPublisher.publishEvent(
                            new AnswerCompletedEvent(info.tenantId(), info.appId(), question, result));
                    emitter.complete();
                } catch (RuntimeException ex) {
                    log.error("[tenant={}][trace={}] 流式问答失败", info.tenantId(), info.traceId(), ex);
                    send(emitter, closed, "error", Map.of("message", "问答处理失败，请重试"));
                    emitter.complete();
                } finally {
                    TraceIds.clear();
                }
            });
        } catch (RejectedExecutionException ex) {
            log.warn("[tenant={}][trace={}] 流式队列已满，拒绝本次请求", info.tenantId(), info.traceId());
            send(emitter, closed, "error", Map.of("message", "当前排队已满，请稍后重试"));
            emitter.complete();
        }
        return emitter;
    }

    /**
     * 写一个 SSE 事件。客户端断开后置位 {@code closed} 并停止后续发送，
     * 生成过程仍然走完——否则统计口径里这次问答会凭空消失。
     */
    private void send(SseEmitter emitter, AtomicBoolean closed, String event, Object data) {
        if (closed.get()) {
            return;
        }
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException ex) {
            closed.set(true);
        }
    }

    @Operation(
            summary = "反馈（有用/无用 + 备注）",
            description = "traceId 传 ask 响应里的 traceId，负反馈进入租户的待优化列表；签名规则同问答接口，"
                    + "签名串第二段为 POST、第三段为 /openapi/v1/qa/feedback。"
                    + "可选 Idempotency-Key：同键重复提交只记一次反馈，避免用户连点把负反馈放大。")
    @Parameters({
        @Parameter(name = "X-App-Id", in = ParameterIn.HEADER, required = true, description = "应用标识"),
        @Parameter(name = "X-Timestamp", in = ParameterIn.HEADER, required = true, description = "Unix 时间戳，容差 ±300s"),
        @Parameter(name = "X-Nonce", in = ParameterIn.HEADER, required = true, description = "一次性随机串"),
        @Parameter(name = "X-Signature", in = ParameterIn.HEADER, required = true, description = "HMAC-SHA256 签名"),
        @Parameter(
                name = "Idempotency-Key",
                in = ParameterIn.HEADER,
                required = false,
                description = "幂等键，1–64 位 [A-Za-z0-9._:-]；同键只记一次反馈，与 ask 的键空间相互独立")
    })
    @PostMapping("/qa/feedback")
    public ApiResponse<Void> feedback(
            @Valid @RequestBody FeedbackRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletResponse response) {
        TenantInfo info = requireTenant();
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            response.setHeader(REPLAY_HEADER, "false");
            publishFeedback(info, request);
            return ApiResponse.<Void>ok(null);
        }
        String key = idempotencyKey(info, idempotencyKey, "feedback");
        if (!idempotencyStore.tryLock(key, idempotencyTtl)) {
            if (idempotencyStore.result(key).isPresent()) {
                response.setHeader(REPLAY_HEADER, "true");
                return ApiResponse.<Void>ok(null);
            }
            throw new BizException(ErrorCode.IDEMPOTENT_IN_PROGRESS);
        }
        try {
            publishFeedback(info, request);
        } catch (RuntimeException ex) {
            idempotencyStore.release(key);
            throw ex;
        }
        // 反馈没有返回体，占位值只用于区分"已完成"与"处理中"
        idempotencyStore.complete(key, "OK", idempotencyTtl);
        response.setHeader(REPLAY_HEADER, "false");
        return ApiResponse.<Void>ok(null);
    }

    private void publishFeedback(TenantInfo info, FeedbackRequest request) {
        String traceId = request.traceId() == null || request.traceId().isBlank() ? info.traceId() : request.traceId();
        Long faqId = request.faqId();
        eventPublisher.publishEvent(new FeedbackEvent(
                info.tenantId(),
                info.appId(),
                traceId,
                faqId,
                Boolean.TRUE.equals(request.useful()),
                request.remark()));
    }

    private AnswerResult answer(TenantInfo info, AskRequest request) {
        return answer(info, request.question(), request.topK(), request.sessionId());
    }

    private AnswerResult answer(TenantInfo info, String question, Integer topK, String sessionId) {
        rejectIfNotReserved(info);
        AnswerResult result = pipeline.answer(
                new AskCommand(info.tenantId(), info.appId(), question, topK, sessionId, info.traceId()));
        recordUsage(info, result);
        eventPublisher.publishEvent(new AnswerCompletedEvent(info.tenantId(), info.appId(), question, result));
        return result;
    }

    /**
     * 生成前预授权。免费档额度用尽返回「套餐额度已用尽（BIL2001）」，
     * 付费档超额但可用额度不足才返回「余额不足（BIL2003）」；基础设施异常向上抛出，不静默放行。
     */
    private void rejectIfNotReserved(TenantInfo info) {
        if (usageMeter == null) {
            return;
        }
        UsageMeterPort.ReserveOutcome outcome;
        try {
            outcome = usageMeter.reserve(info.tenantId(), info.traceId());
        } catch (RuntimeException ex) {
            log.error("[tenant={}][trace={}] 计费预授权失败", info.tenantId(), info.traceId(), ex);
            throw new BizException(ErrorCode.SYSTEM_ERROR, "计费预授权暂不可用，请稍后重试");
        }
        if (outcome == UsageMeterPort.ReserveOutcome.QUOTA_EXCEEDED) {
            throw new BizException(ErrorCode.BIL_QUOTA_EXCEEDED, "本周期套餐额度已用尽，升级套餐后继续使用");
        }
        if (outcome == UsageMeterPort.ReserveOutcome.BALANCE_INSUFFICIENT) {
            throw new BizException(ErrorCode.BIL_BALANCE_INSUFFICIENT, "可用额度不足，请充值后重试");
        }
    }

    /**
     * 返回答案前同步记账。失败向上抛出，调用方收到错误而不是“答了但没计费”。
     * 幂等回放不再重复记账；同一 trace 重复写由唯一键兜底。
     */
    private void recordUsage(TenantInfo info, AnswerResult result) {
        if (usageMeter == null) {
            return;
        }
        long calls = result.source() == AnswerResult.Source.REJECTED ? 0 : 1;
        long promptTokens = result.usage() == null || result.usage().promptTokens() == null
                ? 0
                : result.usage().promptTokens();
        long completionTokens = result.usage() == null || result.usage().completionTokens() == null
                ? 0
                : result.usage().completionTokens();
        try {
            usageMeter.record(new UsageMeterPort.UsageEvent(
                    info.tenantId(),
                    info.traceId(),
                    calls,
                    promptTokens,
                    completionTokens,
                    result.source() == null ? "UNKNOWN" : result.source().name()));
        } catch (RuntimeException ex) {
            log.error("[tenant={}][trace={}] 计费计量写入失败，拒绝返回未计费答案", info.tenantId(), info.traceId(), ex);
            throw new BizException(ErrorCode.BIL_METER_UNAVAILABLE, "计费计量暂不可用，请稍后重试");
        }
    }

    /** 幂等键按「应用 + 端点」隔离：同一串 key 在两个应用、或 ask 与 feedback 之间互不影响。 */
    private String idempotencyKey(TenantInfo info, String rawKey, String endpoint) {
        if (!IDEMPOTENCY_KEY.matcher(rawKey).matches()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "Idempotency-Key 只能由 1–64 位字母、数字、点、下划线、冒号、短横线组成");
        }
        String appId = info.appId() == null ? "unknown" : info.appId();
        return appId + ":" + endpoint + ":" + rawKey;
    }

    private ApiResponse<AnswerResult> replay(String json, HttpServletResponse response) {
        try {
            AnswerResult result = objectMapper.readValue(json, AnswerResult.class);
            response.setHeader(REPLAY_HEADER, "true");
            return ApiResponse.ok(result);
        } catch (JsonProcessingException ex) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "幂等结果无法回放，请更换 Idempotency-Key 重试");
        }
    }

    private String serialize(AnswerResult result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException ex) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "问答结果序列化失败");
        }
    }

    private TenantInfo requireTenant() {
        TenantInfo info = TenantContext.get();
        if (info == null || info.tenantId() == null) {
            throw new BizException(ErrorCode.TENANT_MISSING);
        }
        return info;
    }
}
