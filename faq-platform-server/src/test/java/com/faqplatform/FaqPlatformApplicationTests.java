package com.faqplatform;

import com.faqplatform.core.pipeline.AnswerPipeline;
import com.faqplatform.core.pipeline.PluginRegistry;
import com.faqplatform.core.repository.FaqStore;
import com.faqplatform.faq.service.FaqService;
import com.faqplatform.openapi.support.NonceStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 上下文装配冒烟测试：不连 MySQL（Flyway 关闭、使用 H2），验证各模块自动装配与插件注册。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:faq;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.flyway.enabled=false"
})
class FaqPlatformApplicationTests {

    @Autowired
    private ApplicationContext context;

    @Test
    void contextLoadsWithCoreBeans() {
        assertNotNull(context.getBean(AnswerPipeline.class));
        assertNotNull(context.getBean(PluginRegistry.class));
        assertNotNull(context.getBean(FaqStore.class));
        assertNotNull(context.getBean(FaqService.class));
        assertNotNull(context.getBean(NonceStore.class));
    }

    @Test
    void litePluginsRegistered() {
        PluginRegistry registry = context.getBean(PluginRegistry.class);
        assertTrue(registry.searchByName("memory").isPresent(), "Lite 模式应注册内存召回插件");
        assertTrue(registry.filters().stream().anyMatch(plugin -> "sensitive-word".equals(plugin.name())),
                "应注册敏感词过滤插件");
    }

    @Test
    void pipelineFallsBackWhenNoFaqData() {
        AnswerPipeline pipeline = context.getBean(AnswerPipeline.class);
        var result = pipeline.answer(new com.faqplatform.core.model.AskCommand(
                999L, "demo-app", "如何申请账号", 3, null, "trace-test"));
        assertEquals(com.faqplatform.core.model.AnswerResult.Source.FALLBACK, result.source());
    }
}
