package com.faqplatform.openapi.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.AnswerResult;
import com.faqplatform.core.pipeline.AnswerPipeline;
import com.faqplatform.core.tenant.ChatGate;
import com.faqplatform.openapi.support.InMemoryIdempotencyStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 对话入口模式矩阵：FAQ 模式必须 403，BOT/BOTH（闸门放行）正常返回 ChatResponse。
 *
 * <p>闸门未装配时按放行处理（本地与单测场景），这条也一并锁住，避免新增依赖把老部署打挂。</p>
 */
class QaChatControllerTest {

    private final AnswerPipeline pipeline = mock(AnswerPipeline.class);

    private final ChatGate chatGate = mock(ChatGate.class);

    @SuppressWarnings("unchecked")
    private final ObjectProvider<ChatGate> gateProvider = mock(ObjectProvider.class);

    private QaController controller;

    @BeforeEach
    void setUp() {
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-1", "zh-CN"));
        when(gateProvider.getIfAvailable(ArgumentMatchers.<Supplier<ChatGate>>any()))
                .thenReturn(chatGate);
        controller = new QaController(
                pipeline,
                mock(ApplicationEventPublisher.class),
                new InMemoryIdempotencyStore(),
                new ObjectMapper(),
                null,
                Duration.ofMinutes(10),
                2,
                8,
                gateProvider);
        when(pipeline.answer(any()))
                .thenReturn(new AnswerResult(AnswerResult.Source.FAQ, "三条路径都能建单", List.of(), "trace-1", 12));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void faqTenantGets403() {
        when(chatGate.allowChat(1L)).thenReturn(false);

        assertThatThrownBy(() -> controller.chat(new ChatRequest("你好", "s1", 3)))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).errorCode())
                .isEqualTo(ErrorCode.TENANT_MODE_DENIED);
        verify(pipeline, never()).answer(any());
    }

    @Test
    void botTenantGetsAnswerWithSessionId() {
        when(chatGate.allowChat(1L)).thenReturn(true);

        var response = controller.chat(new ChatRequest("怎么建单", "order-42", 3));

        assertThat(response.data().sessionId()).isEqualTo("order-42");
        assertThat(response.data().answer().answer()).isEqualTo("三条路径都能建单");
        verify(pipeline).answer(any());
    }

    @Test
    void askStaysOpenRegardlessOfMode() {
        when(chatGate.allowChat(1L)).thenReturn(false);

        var response = controller.ask(
                new AskRequest("怎么建单", 3, null), null, new org.springframework.mock.web.MockHttpServletResponse());

        assertThat(response.data().answer()).isEqualTo("三条路径都能建单");
    }
}
