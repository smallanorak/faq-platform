package com.faqplatform.admin.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.faq.service.FaqBatchService;
import com.faqplatform.faq.service.FaqCommand;
import com.faqplatform.faq.service.FaqDocumentService;
import com.faqplatform.faq.service.FaqImportExportService;
import com.faqplatform.faq.service.FaqService;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;

/**
 * 管理端 FAQ 接口：租户与操作人取自令牌上下文、请求体到命令对象的映射、非法枚举值拒绝。
 * （参数校验与状态机细节分别由 FaqCommand 与 FaqServiceTest 覆盖，这里只管 Controller 自身职责。）
 */
class FaqAdminControllerTest {

    private final FaqService faqService = mock(FaqService.class);
    private final FaqImportExportService importExportService = mock(FaqImportExportService.class);
    private final FaqBatchService batchService = mock(FaqBatchService.class);
    private final FaqDocumentService documentService = mock(FaqDocumentService.class);
    private final FaqAdminController controller =
            new FaqAdminController(faqService, importExportService, batchService, documentService);

    @BeforeEach
    void login() {
        TenantContext.set(new TenantInfo(7L, "admin", "trace-1", "zh-CN"));
    }

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    void createMapsRequestAndClampsWeight() {
        when(faqService.create(eq(7L), any(FaqCommand.class), eq("admin"))).thenReturn(88L);
        FaqRequest request =
                new FaqRequest("如何重置密码", "点忘记密码", null, 3L, List.of("账号"), List.of("密码忘了"), 500, null, null, null);

        ApiResponse<Long> response = controller.create(request);

        assertEquals(88L, response.data().longValue());
        ArgumentCaptor<FaqCommand> captor = ArgumentCaptor.forClass(FaqCommand.class);
        verify(faqService).create(eq(7L), captor.capture(), eq("admin"));
        FaqCommand command = captor.getValue();
        assertEquals("如何重置密码", command.question());
        assertEquals(FaqDoc.AnswerType.TEXT, command.answerType(), "answerType 缺省为 TEXT");
        assertEquals(100, command.weight(), "越界权重在命令对象里收敛到边界");
        assertEquals(List.of("密码忘了"), command.synonyms());
        assertFalse(command.publish(), "publish 缺省为 false");
    }

    @Test
    void createRejectsUnknownAnswerType() {
        FaqRequest request = new FaqRequest("问题", "答案", "video", null, null, null, 0, true, null, null);

        BizException ex = assertThrows(BizException.class, () -> controller.create(request));
        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
    }

    @Test
    void changeStatusRejectsUnknownValue() {
        BizException ex =
                assertThrows(BizException.class, () -> controller.changeStatus(5L, new StatusRequest("ARCHIVED")));
        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
    }

    @Test
    void changeStatusAcceptsLowercaseValue() {
        controller.changeStatus(5L, new StatusRequest("published"));

        verify(faqService).transition(7L, 5L, FaqDoc.Status.PUBLISHED, "admin");
    }

    @Test
    void deleteUsesTenantAndOperatorFromContext() {
        controller.delete(5L);

        verify(faqService).delete(7L, 5L, "admin");
    }

    @Test
    void pagePassesTenantAndFiltersThrough() {
        ApiResponse<?> response = controller.page(2, 50, "PUBLISHED", "退款", 3L, "财务");

        verify(faqService).page(7L, "PUBLISHED", "退款", 3L, "财务", 2, 50);
        assertNull(response.data(), "未 stub 时透传 service 返回（null），Controller 不额外加工");
    }

    @Test
    void pageToleratesMissingOptionalFilters() {
        controller.page(1, 20, null, null, null, null);

        verify(faqService).page(7L, null, null, null, null, 1, 20);
    }

    @Test
    void exportSetsCsvHeaders() {
        when(importExportService.export(7L)).thenReturn("question,answer\n\"问题\",\"答案\"\n");

        ResponseEntity<byte[]> response = controller.export();

        assertEquals(200, response.getStatusCode().value());
        assertTrue(response.getHeaders().getContentType().toString().startsWith("text/csv"));
        String disposition = response.getHeaders().getContentDisposition().toString();
        assertTrue(disposition.contains("faq-7-"), "文件名带租户与日期，避免多租户互相覆盖：" + disposition);
        assertTrue(disposition.contains("attachment"));
    }
}
