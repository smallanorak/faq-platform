package com.faqplatform.faq.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.faqplatform.core.exception.BizException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;

class FaqDocumentPreviewTest {

    private FaqService faqService;

    private FaqDocumentService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        faqService = mock(FaqService.class);
        ObjectProvider<com.faqplatform.core.pipeline.PluginRegistry> registry = mock(ObjectProvider.class);
        service = new FaqDocumentService(faqService, registry, mock(ApplicationEventPublisher.class));
    }

    @Test
    void byBlankSplitsParagraphs() {
        FaqDocumentService.Preview preview =
                service.preview(1L, "a.md", "退款多久到账\n一般 1-3 天。\n\n如何开发票\n在个人中心申请。", "BY_BLANK", 800);

        assertThat(preview.total()).isEqualTo(2);
        assertThat(preview.items())
                .extracting(FaqDocumentService.DraftItem::question)
                .containsExactly("退款多久到账", "如何开发票");
    }

    @Test
    void byHeadingUsesHeadingAsQuestion() {
        FaqDocumentService.Preview preview =
                service.preview(1L, "a.md", "# 退款政策\n1-3 天到账。\n\n# 发票\n个人中心申请。", "BY_HEADING", 800);

        assertThat(preview.items())
                .extracting(FaqDocumentService.DraftItem::question)
                .containsExactly("退款政策", "发票");
        assertThat(preview.items().get(0).answer()).isEqualTo("1-3 天到账。");
    }

    @Test
    void byLengthKeepsChunksUnderLimit() {
        String content = "第一段内容".repeat(10) + "\n\n" + "第二段内容".repeat(10);
        FaqDocumentService.Preview preview = service.preview(1L, "a.txt", content, "BY_LENGTH", 200);

        assertThat(preview.items()).isNotEmpty();
        preview.items().forEach(item -> assertThat(item.answer().length()).isLessThanOrEqualTo(220));
    }

    @Test
    void qaDirectParsesPairsAndRejectsBadFormat() {
        FaqDocumentService.Preview preview =
                service.preview(1L, "a.txt", "Q: 怎么退款？\nA: 在订单页申请。\n\n问：能开发票吗\n答：可以。", "QA_DIRECT", 800);
        assertThat(preview.items())
                .extracting(FaqDocumentService.DraftItem::answer)
                .containsExactly("在订单页申请。", "可以。");

        assertThatThrownBy(() -> service.preview(1L, "a.txt", "没有问答格式", "QA_DIRECT", 800))
                .isInstanceOf(BizException.class);
    }

    @Test
    void commitCreatesDraftsAndRejectsEmptyAnswer() {
        service.commit(
                1L,
                List.of(
                        new FaqDocumentService.DraftItem("问题一", "答案一", "源"),
                        new FaqDocumentService.DraftItem("问题二", "答案二", "")),
                "user:1");

        verify(faqService, times(2)).create(eq(1L), any(FaqCommand.class), eq("user:1"));

        assertThatThrownBy(
                        () -> service.commit(1L, List.of(new FaqDocumentService.DraftItem("问题", "  ", "")), "user:1"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.commit(1L, List.of(), "user:1")).isInstanceOf(BizException.class);
    }

    @Test
    void unknownStrategyIsRejected() {
        assertThatThrownBy(() -> service.preview(1L, "a.txt", "内容", "BY_LLM", 800))
                .isInstanceOf(BizException.class);
    }
}
