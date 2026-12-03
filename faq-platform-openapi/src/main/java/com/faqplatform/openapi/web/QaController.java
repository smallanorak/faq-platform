package com.faqplatform.openapi.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.event.AnswerCompletedEvent;
import com.faqplatform.core.event.FeedbackEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.AnswerResult;
import com.faqplatform.core.model.AskCommand;
import com.faqplatform.core.pipeline.AnswerPipeline;
import com.faqplatform.core.web.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.RestController;

/**
 * 对外开放问答接口。租户上下文由签名过滤器写入，Controller 不再解析任何租户参数。
 */
@Tag(name = "开放接口", description = "签名鉴权的问答与反馈")
@RestController
@RequestMapping("/openapi/v1")
public class QaController {

    private final AnswerPipeline pipeline;
    private final ApplicationEventPublisher eventPublisher;

    public QaController(AnswerPipeline pipeline, ApplicationEventPublisher eventPublisher) {
        this.pipeline = pipeline;
        this.eventPublisher = eventPublisher;
    }

    @Operation(summary = "问答（HMAC-SHA256 签名）")
    @PostMapping("/qa/ask")
    public ApiResponse<AnswerResult> ask(@Valid @RequestBody AskRequest request) {
        TenantInfo info = requireTenant();
        AnswerResult result = pipeline.answer(new AskCommand(info.tenantId(), info.appId(),
                request.question(), request.topK(), request.sessionId(), info.traceId()));
        eventPublisher.publishEvent(new AnswerCompletedEvent(info.tenantId(), info.appId(), request.question(), result));
        return ApiResponse.ok(result);
    }

    @Operation(summary = "反馈（有用/无用 + 备注）")
    @PostMapping("/qa/feedback")
    public ApiResponse<Void> feedback(@Valid @RequestBody FeedbackRequest request) {
        TenantInfo info = requireTenant();
        String traceId = request.traceId() == null || request.traceId().isBlank()
                ? info.traceId() : request.traceId();
        Long faqId = request.faqId();
        eventPublisher.publishEvent(new FeedbackEvent(info.tenantId(), info.appId(), traceId, faqId,
                Boolean.TRUE.equals(request.useful()), request.remark()));
        return ApiResponse.<Void>ok(null);
    }

    private TenantInfo requireTenant() {
        TenantInfo info = TenantContext.get();
        if (info == null || info.tenantId() == null) {
            throw new BizException(ErrorCode.TENANT_MISSING);
        }
        return info;
    }
}
