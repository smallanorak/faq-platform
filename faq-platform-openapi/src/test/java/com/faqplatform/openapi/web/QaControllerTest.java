package com.faqplatform.openapi.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.event.FeedbackEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.AnswerResult;
import com.faqplatform.core.pipeline.AnswerPipeline;
import com.faqplatform.openapi.support.InMemoryIdempotencyStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 幂等键三条主路径：不带键照常处理、同键回放首次结果、处理中撞键返回 409；
 * 外加非法键与失败释放占位两个边界。
 */
class QaControllerTest {

    private static final Duration TTL = Duration.ofMinutes(10);

    private final AnswerPipeline pipeline = mock(AnswerPipeline.class);

    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);

    private final InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();

    private final QaController controller = new QaController(pipeline, publisher, store,
            new ObjectMapper(), TTL, 2, 8);

    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-1", "zh-CN"));
        response = new MockHttpServletResponse();
        when(pipeline.answer(any())).thenReturn(
                new AnswerResult(AnswerResult.Source.FAQ, "重置密码请点忘记密码", List.of(), "trace-1", 3));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void withoutKeyEveryCallReachesPipeline() {
        controller.ask(new AskRequest("怎么重置密码", 3, "s1"), null, response);
        controller.ask(new AskRequest("怎么重置密码", 3, "s1"), null, response);

        verify(pipeline, times(2)).answer(any());
        assertThat(response.getHeader("Idempotent-Replay")).isEqualTo("false");
    }

    @Test
    void sameKeyReplaysFirstResultWithoutCallingPipelineAgain() {
        var first = controller.ask(new AskRequest("怎么重置密码", 3, "s1"), "order-1001", response);
        // 第二次走新的请求链路（traceId 变了），但结果必须是首次那份
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-2", "zh-CN"));
        var secondResponse = new MockHttpServletResponse();
        var second = controller.ask(new AskRequest("怎么重置密码", 3, "s1"), "order-1001", secondResponse);

        verify(pipeline, times(1)).answer(any());
        assertThat(secondResponse.getHeader("Idempotent-Replay")).isEqualTo("true");
        // 回放的是首次结果本身，traceId 也是首次的，方便调用方拿它去反馈
        assertThat(second.data().traceId()).isEqualTo(first.data().traceId()).isEqualTo("trace-1");
        assertThat(second.traceId()).isEqualTo("trace-2");
        assertThat(second.data().answer()).isEqualTo("重置密码请点忘记密码");
        assertThat(second.data().costMs()).isEqualTo(3);
    }

    @Test
    void keyStillInProgressReturnsConflict() {
        assertThat(store.tryLock("demo-app:ask:order-1001", TTL)).isTrue();

        assertThatThrownBy(() -> controller.ask(new AskRequest("怎么重置密码", 3, null),
                "order-1001", response))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).errorCode())
                .isEqualTo(ErrorCode.IDEMPOTENT_IN_PROGRESS);
        verify(pipeline, times(0)).answer(any());
    }

    @Test
    void illegalKeyRejectedBeforeAnyWork() {
        assertThatThrownBy(() -> controller.ask(new AskRequest("怎么重置密码", 3, null),
                "bad key with space", response))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).errorCode())
                .isEqualTo(ErrorCode.PARAM_INVALID);
        verify(pipeline, times(0)).answer(any());
    }

    @Test
    void failureReleasesKeySoClientCanRetry() {
        when(pipeline.answer(any())).thenThrow(new BizException(ErrorCode.SYSTEM_ERROR, "模型超时"));

        assertThatThrownBy(() -> controller.ask(new AskRequest("怎么重置密码", 3, null),
                "order-1002", response))
                .isInstanceOf(BizException.class);
        // 占位已释放，同一个键可以重新抢到
        assertThat(store.tryLock("demo-app:ask:order-1002", TTL)).isTrue();
    }

    @Test
    void feedbackKeyPublishesOnlyOnce() {
        var request = new FeedbackRequest("trace-1", 1L, false, "答案是旧的");
        controller.feedback(request, "fb-1", response);
        var secondResponse = new MockHttpServletResponse();
        controller.feedback(request, "fb-1", secondResponse);

        verify(publisher, times(1)).publishEvent(any(FeedbackEvent.class));
        assertThat(response.getHeader("Idempotent-Replay")).isEqualTo("false");
        assertThat(secondResponse.getHeader("Idempotent-Replay")).isEqualTo("true");
        // 回放仍返回成功，调用方不需要区分首次与重试
        assertThat(secondResponse.getStatus()).isEqualTo(200);
    }

    @Test
    void feedbackWithoutKeyPublishesEveryTime() {
        var request = new FeedbackRequest("trace-1", 1L, true, null);
        controller.feedback(request, null, new MockHttpServletResponse());
        controller.feedback(request, null, new MockHttpServletResponse());

        verify(publisher, times(2)).publishEvent(any(FeedbackEvent.class));
    }

    @Test
    void askAndFeedbackUseSeparateKeySpaces() {
        controller.ask(new AskRequest("怎么重置密码", 3, null), "shared-key", response);
        var feedbackResponse = new MockHttpServletResponse();
        controller.feedback(new FeedbackRequest("trace-1", 1L, true, null), "shared-key", feedbackResponse);

        // 同一个字面量键：ask 的结果不能把 feedback 挡成"已处理"
        verify(pipeline, times(1)).answer(any());
        verify(publisher, times(1)).publishEvent(any(FeedbackEvent.class));
        assertThat(feedbackResponse.getHeader("Idempotent-Replay")).isEqualTo("false");
    }
}
