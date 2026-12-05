package com.faqplatform.core.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * SPI 默认实现的契约测试。
 *
 * <p>这些 default 方法不是可选的便利实现，而是插件作者不写任何代码时拿到的行为：
 * 排序 100、默认启用、默认支持所有请求、批量向量化退化为逐个调用、单条失效退化为整租户失效。
 * 任何一条被改动（例如有人把 order() 从 100 改成 0，或让 supports() 默认返回 false），
 * 所有下游插件的注册顺序与召回行为都会静默变化，所以这里逐个钉住。
 */
class PluginContractDefaultsTest {

    @Test
    @DisplayName("FaqPlugin：默认排序 100、默认启用")
    void faqPluginDefaults() {
        FaqPlugin plugin = () -> "demo";

        assertEquals("demo", plugin.name());
        assertEquals(100, plugin.order());
        assertTrue(plugin.enabled());
    }

    @Test
    @DisplayName("SearchPlugin：默认对所有请求声明支持，包括空请求")
    void searchPluginSupportsEverythingByDefault() {
        SearchPlugin plugin = new SearchPlugin() {
            @Override
            public String name() {
                return "demo";
            }

            @Override
            public List<FaqHit> search(SearchRequest request) {
                return List.of();
            }
        };

        SearchRequest request = new SearchRequest(1L, "怎么退款", 5, 0.5d, null, "trace-1");

        assertTrue(plugin.supports(request));
        // 默认实现完全不看参数，null 也不能抛 NPE——插件链在请求构造失败时仍要能走通。
        assertTrue(plugin.supports(null));
    }

    @Test
    @DisplayName("EmbeddingPlugin：默认维度 0，embedBatch 按输入顺序逐个向量化")
    void embeddingPluginBatchesInOrder() {
        List<String> seen = new ArrayList<>();
        EmbeddingPlugin plugin = new EmbeddingPlugin() {
            @Override
            public String name() {
                return "embed";
            }

            @Override
            public float[] embed(String text) {
                seen.add(text);
                return new float[] {text.length()};
            }
        };

        assertEquals(0, plugin.dimension());

        List<float[]> vectors = plugin.embedBatch(Arrays.asList("a", "bb", "ccc"));

        // 顺序必须与输入一致：召回侧按位置把向量和原始 FAQ 对应，错位就是答错问题。
        assertEquals(List.of("a", "bb", "ccc"), seen);
        assertEquals(3, vectors.size());
        assertEquals(1f, vectors.get(0)[0]);
        assertEquals(2f, vectors.get(1)[0]);
        assertEquals(3f, vectors.get(2)[0]);
    }

    @Test
    @DisplayName("EmbeddingPlugin：空输入得到空结果，不调用实现方")
    void embeddingPluginHandlesEmptyBatch() {
        List<String> seen = new ArrayList<>();
        EmbeddingPlugin plugin = new EmbeddingPlugin() {
            @Override
            public String name() {
                return "embed";
            }

            @Override
            public float[] embed(String text) {
                seen.add(text);
                return new float[] {1f};
            }
        };

        assertTrue(plugin.embedBatch(List.of()).isEmpty());
        assertTrue(seen.isEmpty());
    }

    @Test
    @DisplayName("SearchIndexInvalidator：双参失效默认退化为整租户失效")
    void invalidatorDegradesToTenantWide() {
        List<String> calls = new ArrayList<>();
        SearchIndexInvalidator invalidator = tenantId -> calls.add("tenant:" + tenantId);

        invalidator.invalidate(7L, 42L);
        // 文档约定 faqId 为 null 等价于整租户失效，默认实现必须同样处理。
        invalidator.invalidate(7L, null);

        assertEquals(List.of("tenant:7", "tenant:7"), calls);
    }
}
