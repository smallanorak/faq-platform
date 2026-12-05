package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.spi.SystemPromptStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 租户提示词接口：读、写、清除分支，以及 Lite 形态（没有存储实现）的降级。
 */
class LlmSettingsControllerTest {

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("读取当前租户提示词")
    void returnsPrompt() {
        SystemPromptStore store = mock(SystemPromptStore.class);
        when(store.promptFor(7L)).thenReturn("称呼同事，回答不超过 100 字");
        TenantContext.set(new TenantInfo(7L, "admin", "t-1", "zh-CN"));

        LlmSettingsController.LlmSettings settings = controller(store).get().data();

        assertThat(settings.systemPrompt()).isEqualTo("称呼同事，回答不超过 100 字");
        assertThat(settings.available()).isTrue();
        assertThat(settings.maxLength()).isEqualTo(1000);
    }

    @Test
    @DisplayName("PUT 写入后回读，空白表示清除")
    void updateWritesAndReadsBack() {
        SystemPromptStore store = mock(SystemPromptStore.class);
        TenantContext.set(new TenantInfo(7L, "admin", "t-1", "zh-CN"));

        controller(store).update(new LlmSettingsController.UpdateRequest("新口径"));
        controller(store).update(new LlmSettingsController.UpdateRequest("  "));

        org.mockito.Mockito.verify(store).save(7L, "新口径");
        org.mockito.Mockito.verify(store).save(7L, "  ");
    }

    @Test
    @DisplayName("没有存储实现：GET 标记不可用，PUT 返回 503")
    void liteModeWithoutStore() {
        LlmSettingsController controller = controller(null);

        assertThat(controller.get().data().available()).isFalse();
        TenantContext.set(new TenantInfo(7L, "admin", "t-1", "zh-CN"));

        assertThatThrownBy(() -> controller.update(new LlmSettingsController.UpdateRequest("x")))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).errorCode())
                .isEqualTo(ErrorCode.PLUGIN_UNAVAILABLE);
    }

    @SuppressWarnings("unchecked")
    private LlmSettingsController controller(SystemPromptStore store) {
        ObjectProvider<SystemPromptStore> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(store);
        return new LlmSettingsController(provider);
    }
}
