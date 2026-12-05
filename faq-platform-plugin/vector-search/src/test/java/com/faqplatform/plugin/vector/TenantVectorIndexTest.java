package com.faqplatform.plugin.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.model.FaqDoc;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 内存向量索引的纯计算测试：不依赖网络，验证余弦相似度与按 faqId 增量维护。
 */
class TenantVectorIndexTest {

    @Test
    void cosineComputesExpectedValues() {
        assertEquals(1.0, TenantVectorIndex.cosine(new float[] {1, 0}, new float[] {1, 0}), 1e-6);
        assertEquals(0.0, TenantVectorIndex.cosine(new float[] {1, 0}, new float[] {0, 1}), 1e-6);
        assertEquals(1.0, TenantVectorIndex.cosine(new float[] {1, 1}, new float[] {1, 1}), 1e-6);
        assertEquals(0.0, TenantVectorIndex.cosine(new float[] {1, 1}, new float[] {1}), 1e-6, "维度不一致按 0 处理");
        assertEquals(0.0, TenantVectorIndex.cosine(new float[] {0, 0}, new float[] {1, 1}), 1e-6, "零向量按 0 处理");
    }

    @Test
    void searchReturnsNearestVectorFirst() {
        TenantVectorIndex index = new TenantVectorIndex();
        index.put(doc(1L, "如何重置密码"), List.of(new float[] {1, 0, 0}));
        index.put(doc(2L, "如何申请报销"), List.of(new float[] {0, 1, 0}));

        List<TenantVectorIndex.Scored> result = index.search(new float[] {1, 0.1f, 0}, null);

        assertEquals(2, result.size());
        assertEquals(1L, result.get(0).entry().faqId(), "最接近查询向量的条目应排在最前");
        assertTrue(result.get(0).score() > result.get(1).score());
    }

    @Test
    void searchFiltersByCategory() {
        TenantVectorIndex index = new TenantVectorIndex();
        index.put(doc(1L, "重置密码", 10L), List.of(new float[] {1, 0}));
        index.put(doc(2L, "申请报销", 20L), List.of(new float[] {1, 0}));

        List<TenantVectorIndex.Scored> result = index.search(new float[] {1, 0}, 10L);

        assertEquals(1, result.size());
        assertEquals(1L, result.get(0).entry().faqId());
    }

    @Test
    void removeKeepsOtherEntries() {
        TenantVectorIndex index = new TenantVectorIndex();
        index.put(doc(1L, "问题甲"), List.of(new float[] {1, 0}));
        index.put(doc(2L, "问题乙"), List.of(new float[] {0, 1}));

        index.remove(1L);

        assertEquals(1, index.size());
        assertEquals(2L, index.search(new float[] {0, 1}, null).get(0).entry().faqId());
    }

    private static FaqDoc doc(Long id, String question) {
        return doc(id, question, null);
    }

    private static FaqDoc doc(Long id, String question, Long categoryId) {
        return new FaqDoc(
                id,
                1L,
                question,
                "答案",
                FaqDoc.AnswerType.TEXT,
                categoryId,
                List.of(),
                List.of(),
                0,
                FaqDoc.Status.PUBLISHED);
    }
}
