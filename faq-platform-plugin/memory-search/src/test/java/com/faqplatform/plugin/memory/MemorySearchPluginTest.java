package com.faqplatform.plugin.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faqplatform.core.event.FaqChangedEvent;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.repository.FaqStore;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 内存召回插件：排序、截断、阈值、分类过滤、同义命中，以及三种失效粒度。
 */
class MemorySearchPluginTest {

    private static final long TENANT = 1L;

    private FaqStore store;
    private MemorySearchPlugin plugin;

    @BeforeEach
    void setUp() {
        store = mock(FaqStore.class);
        plugin = new MemorySearchPlugin(store, 0.3);
    }

    @Test
    @DisplayName("标准问题完全一致得 1.0 并排在首位")
    void exactQuestionScoresHighest() {
        when(store.listPublished(TENANT))
                .thenReturn(List.of(
                        doc(11L, "如何重置密码", "点忘记密码", null, List.of(), 0),
                        doc(12L, "如何修改手机号", "在设置里改", null, List.of(), 0)));

        List<FaqHit> hits = plugin.search(request("如何重置密码", 5, null));

        assertThat(hits).isNotEmpty();
        assertThat(hits.get(0).faqId()).isEqualTo(11L);
        assertThat(hits.get(0).score()).isEqualTo(1.0);
        assertThat(hits.get(0).matchedBy()).isEqualTo("question");
        assertThat(hits.get(0).answer()).isEqualTo("点忘记密码");
    }

    @Test
    @DisplayName("低于 minScore 的结果被丢弃，不返回空壳")
    void dropsResultsBelowMinScore() {
        when(store.listPublished(TENANT)).thenReturn(List.of(doc(11L, "如何重置密码", "点忘记密码", null, List.of(), 0)));

        assertThat(plugin.search(request("发票抬头怎么开", 5, null))).isEmpty();
    }

    @Test
    @DisplayName("返回条数受 topK 限制")
    void respectsTopK() {
        when(store.listPublished(TENANT))
                .thenReturn(List.of(
                        doc(11L, "如何重置密码", "a", null, List.of(), 0),
                        doc(12L, "如何重置密码啊", "b", null, List.of(), 0),
                        doc(13L, "如何重置密码呢", "c", null, List.of(), 0)));

        assertThat(plugin.search(request("如何重置密码", 2, null))).hasSize(2);
    }

    @Test
    @DisplayName("指定 categoryId 时只在该分类内召回")
    void filtersByCategory() {
        when(store.listPublished(TENANT))
                .thenReturn(
                        List.of(doc(11L, "如何重置密码", "a", 1L, List.of(), 0), doc(12L, "如何重置密码", "b", 2L, List.of(), 0)));

        List<FaqHit> hits = plugin.search(request("如何重置密码", 5, 2L));

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).faqId()).isEqualTo(12L);
    }

    @Test
    @DisplayName("命中同义问法：0.98，matchedBy=synonym")
    void matchesSynonym() {
        when(store.listPublished(TENANT))
                .thenReturn(List.of(doc(11L, "如何重置密码", "点忘记密码", null, List.of("密码忘记了怎么办"), 0)));

        List<FaqHit> hits = plugin.search(request("密码忘记了怎么办", 5, null));

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).faqId()).isEqualTo(11L);
        assertThat(hits.get(0).score()).isEqualTo(0.98);
        assertThat(hits.get(0).matchedBy()).isEqualTo("synonym");
    }

    @Test
    @DisplayName("租户级失效：下次查询重新拉库")
    void tenantInvalidationReloadsOnNextSearch() {
        when(store.listPublished(TENANT)).thenReturn(List.of(doc(11L, "如何重置密码", "a", null, List.of(), 0)));

        plugin.search(request("如何重置密码", 5, null));
        plugin.invalidate(TENANT);
        plugin.search(request("如何重置密码", 5, null));

        verify(store, times(2)).listPublished(TENANT);
    }

    @Test
    @DisplayName("单条失效只替换该条，不重建整个租户索引")
    void singleInvalidationDoesNotReloadWholeIndex() {
        when(store.listPublished(TENANT))
                .thenReturn(List.of(
                        doc(11L, "如何重置密码", "旧答案", null, List.of(), 0),
                        doc(12L, "如何修改手机号", "手机号答案", null, List.of(), 0)));
        plugin.search(request("如何重置密码", 5, null));

        when(store.findById(TENANT, 11L)).thenReturn(Optional.of(doc(11L, "如何重置密码", "新答案", null, List.of(), 0)));
        plugin.onFaqChanged(new FaqChangedEvent(TENANT, 11L, FaqChangedEvent.ChangeType.UPDATED));

        List<FaqHit> hits = plugin.search(request("如何重置密码", 5, null));

        assertThat(hits).extracting(FaqHit::faqId).containsExactly(11L);
        assertThat(hits.get(0).answer()).isEqualTo("新答案");
        verify(store, times(1)).listPublished(TENANT);
    }

    @Test
    @DisplayName("单条失效：库里已删则从索引移除")
    void singleInvalidationRemovesDeletedDoc() {
        when(store.listPublished(TENANT))
                .thenReturn(List.of(
                        doc(11L, "如何重置密码", "a", null, List.of(), 0), doc(12L, "如何修改手机号", "b", null, List.of(), 0)));
        plugin.search(request("如何重置密码", 5, null));

        when(store.findById(TENANT, 11L)).thenReturn(Optional.empty());
        plugin.onFaqChanged(new FaqChangedEvent(TENANT, 11L, FaqChangedEvent.ChangeType.DELETED));

        assertThat(plugin.search(request("如何重置密码", 5, null)))
                .extracting(FaqHit::faqId)
                .doesNotContain(11L);
    }

    @Test
    @DisplayName("索引未构建时单条失效直接返回，不触发查库")
    void singleInvalidationIsNoopWithoutIndex() {
        plugin.invalidate(TENANT, 11L);

        verify(store, times(0)).findById(TENANT, 11L);
        verify(store, times(0)).listPublished(TENANT);
    }

    @Test
    @DisplayName("租户级失效忽略 null 参数")
    void nullTenantInvalidationIsIgnored() {
        plugin.invalidate(null);
        plugin.invalidate(null, 11L);

        verify(store, times(0)).listPublished(TENANT);
    }

    @Test
    @DisplayName("插件标识与顺序固定")
    void exposesPluginIdentity() {
        assertThat(plugin.name()).isEqualTo("memory");
        assertThat(plugin.order()).isEqualTo(10);
    }

    private SearchRequest request(String question, int topK, Long categoryId) {
        return new SearchRequest(TENANT, question, topK, 0.3, categoryId, "trace-test");
    }

    private FaqDoc doc(Long id, String question, String answer, Long categoryId, List<String> synonyms, int weight) {
        return new FaqDoc(
                id,
                TENANT,
                question,
                answer,
                FaqDoc.AnswerType.TEXT,
                categoryId,
                List.of(),
                synonyms,
                weight,
                FaqDoc.Status.PUBLISHED);
    }
}
