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
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.RestController;

/**
 * 对外开放问答接口。租户上下文由签名过滤器写入，Controller 不再解析任何租户参数。
 */
@Tag(name = "开放接口", description = "签名鉴权的问答与反馈")
@SecurityRequirement(name = "app-signature")
@RestController
@RequestMapping("/openapi/v1")
public class QaController {

    private final AnswerPipeline pipeline;
    private final ApplicationEventPublisher eventPublisher;

    public QaController(AnswerPipeline pipeline, ApplicationEventPublisher eventPublisher) {
        this.pipeline = pipeline;
        this.eventPublisher = eventPublisher;
    }

    @Operation(summary = "问答（HMAC-SHA256 签名）",
            description = "签名串六段：appId\\nPOST\\n/openapi/v1/qa/ask\\ntimestamp\\nnonce\\nbody，"
                    + "HMAC-SHA256 后转小写十六进制放 X-Signature。四个签名头每次都变，Swagger 里逐次填写。")
    @Parameters({
            @Parameter(name = "X-App-Id", in = ParameterIn.HEADER, required = true,
                    description = "应用标识，平台端签发"),
            @Parameter(name = "X-Timestamp", in = ParameterIn.HEADER, required = true,
                    description = "秒（10 位）或毫秒（13 位）Unix 时间戳，容差 ±300s"),
            @Parameter(name = "X-Nonce", in = ParameterIn.HEADER, required = true,
                    description = "一次性随机串，重试必须换新值，5 分钟内不可重复"),
            @Parameter(name = "X-Signature", in = ParameterIn.HEADER, required = true,
                    description = "按六段签名串计算的 HMAC-SHA256 小写十六进制")
    })
    @PostMapping("/qa/ask")
    public ApiResponse<AnswerResult> ask(@Valid @RequestBody AskRequest request) {
        TenantInfo info = requireTenant();
        AnswerResult result = pipeline.answer(new AskCommand(info.tenantId(), info.appId(),
                request.question(), request.topK(), request.sessionId(), info.traceId()));
        eventPublisher.publishEvent(new AnswerCompletedEvent(info.tenantId(), info.appId(), request.question(), result));
        return ApiResponse.ok(result);
    }

    @Operation(summary = "反馈（有用/无用 + 备注）",
            description = "traceId 传 ask 响应里的 traceId，负反馈进入租户的待优化列表；签名规则同问答接口，"
                    + "签名串第二段为 POST、第三段为 /openapi/v1/qa/feedback。")
    @Parameters({
            @Parameter(name = "X-App-Id", in = ParameterIn.HEADER, required = true, description = "应用标识"),
            @Parameter(name = "X-Timestamp", in = ParameterIn.HEADER, required = true, description = "Unix 时间戳，容差 ±300s"),
            @Parameter(name = "X-Nonce", in = ParameterIn.HEADER, required = true, description = "一次性随机串"),
            @Parameter(name = "X-Signature", in = ParameterIn.HEADER, required = true, description = "HMAC-SHA256 签名")
    })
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
