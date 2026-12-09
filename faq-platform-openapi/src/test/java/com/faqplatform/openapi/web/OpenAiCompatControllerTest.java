package com.faqplatform.openapi.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.model.AnswerResult;
import com.faqplatform.core.model.AskCommand;
import com.faqplatform.core.model.LlmUsage;
import com.faqplatform.core.net.IpPolicy;
import com.faqplatform.core.pipeline.AnswerPipeline;
import com.faqplatform.core.tenant.ChatGate;
import com.faqplatform.openapi.config.OpenAiCompatProperties;
import com.faqplatform.openapi.support.AppCredentialResolver;
import com.faqplatform.openapi.support.ResolvedAppCredential;
import com.faqplatform.openapi.support.TenantRateLimiter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

/**
 * OpenAI 兼容层四类边界：鉴权、模式矩阵、工具调用拒绝、正常映射。
 *
 * <p>只测协议转换层，不重复测流水线本身；重点是「出错时必须给 OpenAI 风格的
 * {@code {"error":{...}}}」以及「成功时 usage / finish_reason 与官方字段同名」。</p>
 */
class OpenAiCompatControllerTest {

    private static final String SECRET = "s3cr3t-value";

    private static final String TOKEN = "sk-faq-demo-app." + SECRET;

    private final AnswerPipeline pipeline = mock(AnswerPipeline.class);

    private final AppCredentialResolver resolver = mock(AppCredentialResolver.class);

    private final TenantRateLimiter rateLimiter = mock(TenantRateLimiter.class);

    private final ChatGate chatGate = mock(ChatGate.class);

    private final ObjectMapper mapper = new ObjectMapper();

    private final OpenAiCompatProperties properties = new OpenAiCompatProperties(true, "faq-platform", 1024, 40, false);

    private final OpenAiCompatController controller =
            new OpenAiCompatController(pipeline, resolver, rateLimiter, chatGate, mapper, properties);

    @BeforeEach
    void setUp() {
        when(resolver.resolve("demo-app"))
                .thenReturn(Optional.of(new ResolvedAppCredential("demo-app", SECRET, 1L, 0, IpPolicy.off())));
        when(chatGate.allowChat(1L)).thenReturn(true);
        when(pipeline.answer(any()))
                .thenReturn(new AnswerResult(
                        AnswerResult.Source.GENERATED,
                        "三条路径都能建单",
                        List.of(),
                        "trace-1",
                        42,
                        null,
                        new LlmUsage(120, 30)));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void missingTokenReturnsOpenAiError() {
        ResponseEntity<?> response = (ResponseEntity<?>) controller.chatCompletions(body("你好"), request(null));

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        assertThat(((JsonNode) response.getBody()).path("error").path("code").asText())
                .isEqualTo("AUTH401");
        verify(pipeline, never()).answer(any());
    }

    @Test
    void wrongSecretRejected() {
        ResponseEntity<?> response =
                (ResponseEntity<?>) controller.chatCompletions(body("你好"), request("sk-faq-demo-app.wrong"));

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        verify(pipeline, never()).answer(any());
    }

    @Test
    void modelsListsConfiguredModelName() {
        ResponseEntity<?> response = controller.models(request(TOKEN));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        JsonNode data = ((JsonNode) response.getBody()).path("data");
        assertThat(data).hasSize(1);
        assertThat(data.get(0).path("id").asText()).isEqualTo("faq-platform");
    }

    @Test
    void toolsAreRejectedInsteadOfSilentlyIgnored() {
        JsonNode body = body("你好");
        ((com.fasterxml.jackson.databind.node.ObjectNode) body).putArray("tools");

        ResponseEntity<?> response = (ResponseEntity<?>) controller.chatCompletions(body, request(TOKEN));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(((JsonNode) response.getBody()).path("error").path("code").asText())
                .isEqualTo("TOOLS_NOT_SUPPORTED");
        verify(pipeline, never()).answer(any());
    }

    @Test
    void faqTenantIsDeniedByModeGate() {
        when(chatGate.allowChat(1L)).thenReturn(false);

        ResponseEntity<?> response = (ResponseEntity<?>) controller.chatCompletions(body("你好"), request(TOKEN));

        assertThat(response.getStatusCode().value()).isEqualTo(403);
        assertThat(((JsonNode) response.getBody()).path("error").path("code").asText())
                .isEqualTo("TENANT403");
        verify(pipeline, never()).answer(any());
    }

    @Test
    void rateLimitedReturns429() {
        when(resolver.resolve("paced-app"))
                .thenReturn(Optional.of(new ResolvedAppCredential("paced-app", SECRET, 1L, 5, IpPolicy.off())));
        when(rateLimiter.tryAcquire("1:paced-app", 5)).thenReturn(false);

        ResponseEntity<?> response =
                (ResponseEntity<?>) controller.chatCompletions(body("你好"), request("sk-faq-paced-app." + SECRET));

        assertThat(response.getStatusCode().value()).isEqualTo(429);
        assertThat(((JsonNode) response.getBody()).path("error").path("type").asText())
                .isEqualTo("rate_limit_error");
        verify(pipeline, never()).answer(any());
    }

    @Test
    void successMapsContentSourceAndUsage() {
        ResponseEntity<?> response = (ResponseEntity<?>) controller.chatCompletions(body("怎么建单"), request(TOKEN));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        JsonNode root = (JsonNode) response.getBody();
        assertThat(root.path("object").asText()).isEqualTo("chat.completion");
        assertThat(root.path("choices").get(0).path("message").path("content").asText())
                .isEqualTo("三条路径都能建单");
        assertThat(root.path("choices").get(0).path("finish_reason").asText()).isEqualTo("stop");
        assertThat(root.path("faq_source").asText()).isEqualTo("GENERATED");
        assertThat(root.path("usage").path("total_tokens").asInt()).isEqualTo(150);
    }

    @Test
    void faqSessionIdIsPassedToPipelineAndEchoed() {
        JsonNode body = body("怎么建单");
        ((com.fasterxml.jackson.databind.node.ObjectNode) body).put("faq_session_id", "order-42");

        ResponseEntity<?> response = (ResponseEntity<?>) controller.chatCompletions(body, request(TOKEN));

        ArgumentCaptor<AskCommand> captor = ArgumentCaptor.forClass(AskCommand.class);
        verify(pipeline).answer(captor.capture());
        assertThat(captor.getValue().sessionId()).isEqualTo("order-42");
        assertThat(((JsonNode) response.getBody()).path("faq_session_id").asText())
                .isEqualTo("order-42");
    }

    @Test
    void multipartTextContentIsJoined() throws Exception {
        JsonNode body = mapper.readTree(
                """
                {"messages":[{"role":"user","content":[{"type":"text","text":"帮我"},{"type":"text","text":"建单"}]}]}
                """);

        controller.chatCompletions(body, request(TOKEN));

        ArgumentCaptor<AskCommand> captor = ArgumentCaptor.forClass(AskCommand.class);
        verify(pipeline).answer(captor.capture());
        assertThat(captor.getValue().question()).isEqualTo("帮我建单");
    }

    private JsonNode body(String question) {
        com.fasterxml.jackson.databind.node.ObjectNode root = mapper.createObjectNode();
        root.putArray("messages").addObject().put("role", "user").put("content", question);
        return root;
    }

    private MockHttpServletRequest request(String authorization) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/chat/completions");
        if (authorization != null) {
            request.addHeader("Authorization", "Bearer " + authorization);
        }
        return request;
    }
}
