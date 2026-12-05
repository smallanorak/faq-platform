package com.faqplatform.plugin.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faqplatform.core.exception.PluginException;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.repository.FaqStore;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * 语义召回插件测试：mock embedding 客户端与 FaqStore，验证构建、召回与降级。
 */
class VectorSearchPluginTest {

    @Test
    void searchBuildsIndexAndReturnsVectorHits() {
        VectorEmbeddingClient client = mock(VectorEmbeddingClient.class);
        FaqStore store = mock(FaqStore.class);
        FaqDoc doc = doc(1L, "如何重置密码");
        when(store.listPublished(1L)).thenReturn(List.of(doc));
        when(client.embedBatch(anyList(), anyInt())).thenReturn(List.of(new float[] {1, 0, 0}));
        when(client.embed(anyString())).thenReturn(new float[] {1, 0, 0});

        VectorSearchPlugin plugin = new VectorSearchPlugin(client, store, 0.6, 32);
        SearchRequest request = new SearchRequest(1L, "如何重置密码", 5, 0.6, null, "trace");

        List<FaqHit> hits = plugin.search(request);

        assertEquals(1, hits.size());
        assertEquals(1L, hits.get(0).faqId());
        assertEquals("question", hits.get(0).matchedBy());
        assertEquals(1.0, hits.get(0).score(), 1e-3);
    }

    @Test
    void synonymHitIsMarkedAsSynonym() {
        VectorEmbeddingClient client = mock(VectorEmbeddingClient.class);
        FaqStore store = mock(FaqStore.class);
        FaqDoc doc = doc(1L, "如何重置密码").withSynonyms(List.of("密码忘了怎么办"));
        when(store.listPublished(1L)).thenReturn(List.of(doc));
        when(client.embedBatch(anyList(), anyInt())).thenReturn(List.of(new float[] {1, 0, 0}, new float[] {0, 1, 0}));
        when(client.embed(anyString())).thenReturn(new float[] {0, 1, 0});

        VectorSearchPlugin plugin = new VectorSearchPlugin(client, store, 0.6, 32);
        SearchRequest request = new SearchRequest(1L, "密码忘了怎么办", 5, 0.6, null, "trace");

        List<FaqHit> hits = plugin.search(request);

        assertEquals(1, hits.size());
        assertEquals("synonym", hits.get(0).matchedBy());
    }

    @Test
    void embeddingFailureFailsOverToNextPlugin() {
        VectorEmbeddingClient client = mock(VectorEmbeddingClient.class);
        FaqStore store = mock(FaqStore.class);
        when(store.listPublished(1L)).thenReturn(List.of(doc(1L, "如何重置密码")));
        when(client.embedBatch(anyList(), anyInt())).thenReturn(List.of(new float[] {1, 0, 0}));
        when(client.embed(anyString())).thenThrow(new IllegalStateException("服务不可用"));

        VectorSearchPlugin plugin = new VectorSearchPlugin(client, store, 0.6, 32);
        SearchRequest request = new SearchRequest(1L, "如何重置密码", 5, 0.6, null, "trace");

        assertThrows(PluginException.class, () -> plugin.search(request));
        assertFalse(plugin.supports(request), "故障冷却期内应让 Pipeline 落到下一个插件");
    }

    @Test
    void invalidateReindexesSinglePublishedDoc() {
        VectorEmbeddingClient client = mock(VectorEmbeddingClient.class);
        FaqStore store = mock(FaqStore.class);
        FaqDoc doc = doc(1L, "如何重置密码");
        when(store.listPublished(1L)).thenReturn(List.of(doc));
        when(client.embedBatch(anyList(), anyInt())).thenReturn(List.of(new float[] {1, 0, 0}));
        when(client.embed(anyString())).thenReturn(new float[] {1, 0, 0});

        VectorSearchPlugin plugin = new VectorSearchPlugin(client, store, 0.6, 32);
        plugin.search(new SearchRequest(1L, "如何重置密码", 5, 0.6, null, "trace"));

        when(store.findById(1L, 1L)).thenReturn(Optional.of(doc));
        plugin.invalidate(1L, 1L);

        verify(store).findById(1L, 1L);
    }

    private static FaqDoc doc(Long id, String question) {
        return new FaqDoc(
                id, 1L, question, "答案", FaqDoc.AnswerType.TEXT, null, List.of(), List.of(), 0, FaqDoc.Status.PUBLISHED);
    }
}
