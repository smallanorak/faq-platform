package com.faqplatform.core.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.FilterDecision;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.spi.FaqPlugin;
import com.faqplatform.core.spi.FilterPlugin;
import com.faqplatform.core.spi.SearchPlugin;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 插件注册表：按能力分类、同类按 order 择一、跳过停用与不支持的插件。
 */
class PluginRegistryTest {

    private static final SearchRequest REQUEST = new SearchRequest(1L, "如何重置密码", 5, 0.6, null, "t-1");

    @Test
    void classifiesPluginsByCapability() {
        PluginRegistry registry = new PluginRegistry(
                List.of(new FakeSearch("memory", 10, true, true), new FakeFilter("sensitive", 20, true)));

        assertEquals(2, registry.all().size());
        assertTrue(registry.searchByName("memory").isPresent());
        assertEquals(1, registry.filters().size());
        assertTrue(registry.rerank().isEmpty());
        assertTrue(registry.llm().isEmpty());
    }

    @Test
    void picksLowerOrderSearchPlugin() {
        PluginRegistry registry = new PluginRegistry(
                List.of(new FakeSearch("slow", 50, true, true), new FakeSearch("fast", 10, true, true)));

        assertEquals("fast", registry.pickSearch(REQUEST).orElseThrow().name());
    }

    @Test
    void skipsDisabledPlugin() {
        PluginRegistry registry = new PluginRegistry(
                List.of(new FakeSearch("off", 10, false, true), new FakeSearch("on", 50, true, true)));

        assertEquals("on", registry.pickSearch(REQUEST).orElseThrow().name());
        assertTrue(registry.filters().isEmpty());
    }

    @Test
    void skipsPluginThatDoesNotSupportRequest() {
        PluginRegistry registry = new PluginRegistry(
                List.of(new FakeSearch("special", 10, true, false), new FakeSearch("general", 50, true, true)));

        assertEquals("general", registry.pickSearch(REQUEST).orElseThrow().name());
    }

    @Test
    void disabledFilterIsNotReturned() {
        PluginRegistry registry =
                new PluginRegistry(List.of(new FakeFilter("a", 10, false), new FakeFilter("b", 20, true)));

        assertEquals(
                List.of("b"), registry.filters().stream().map(FaqPlugin::name).toList());
    }

    private static final class FakeSearch implements SearchPlugin {

        private final String name;
        private final int order;
        private final boolean enabled;
        private final boolean supportsRequest;

        private FakeSearch(String name, int order, boolean enabled, boolean supportsRequest) {
            this.name = name;
            this.order = order;
            this.enabled = enabled;
            this.supportsRequest = supportsRequest;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public int order() {
            return order;
        }

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public boolean supports(SearchRequest request) {
            return supportsRequest;
        }

        @Override
        public List<FaqHit> search(SearchRequest request) {
            return List.of();
        }
    }

    private record FakeFilter(String name, int order, boolean enabled) implements FilterPlugin {

        @Override
        public FilterDecision check(Long tenantId, String text) {
            return FilterDecision.pass(text);
        }
    }
}
