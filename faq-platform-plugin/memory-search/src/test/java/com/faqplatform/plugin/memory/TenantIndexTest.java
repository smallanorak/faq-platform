package com.faqplatform.plugin.memory;

import com.faqplatform.core.model.FaqDoc;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 单租户内存索引：按 faqId 增量增删改、同义问法可命中、权重只在 1% 内微调。
 */
class TenantIndexTest {

    private static FaqDoc doc(long id, String question, int weight, String... synonyms) {
        return new FaqDoc(id, 1L, question, "答案" + id, FaqDoc.AnswerType.TEXT, null,
                List.of(), List.of(synonyms), weight, FaqDoc.Status.PUBLISHED);
    }

    private static double bestScore(TenantIndex index, String question) {
        return index.search(question, null).stream()
                .mapToDouble(TenantIndex.Scored::score)
                .max()
                .orElse(0);
    }

    @Test
    void putMakesEntrySearchable() {
        TenantIndex index = new TenantIndex(List.of());
        index.put(doc(1L, "如何重置密码", 50));

        assertEquals(1, index.size());
        List<TenantIndex.Scored> hits = index.search("怎么重置密码", null);
        assertEquals(1, hits.size());
        assertEquals(1L, hits.get(0).entry().faqId());
    }

    @Test
    void putReplacesPreviousVersionOfSameFaq() {
        TenantIndex index = new TenantIndex(List.of());
        index.put(doc(1L, "如何重置密码", 50));
        index.put(doc(1L, "如何申请开票", 50, "发票怎么开"));

        assertEquals(1, index.size(), "同一 faqId 只占一组，不叠加");
        assertFalse(index.search("重置密码", null).stream()
                .anyMatch(item -> item.score() >= 0.5), "旧问题已随替换消失");
        assertTrue(index.search("发票怎么开", null).stream()
                .anyMatch(item -> item.entry().synonym()));
    }

    @Test
    void removeDropsAllEntriesOfThatFaq() {
        TenantIndex index = new TenantIndex(List.of(doc(1L, "如何重置密码", 50, "密码忘了"),
                doc(2L, "如何申请开票", 50)));

        index.remove(1L);

        assertEquals(1, index.size());
        assertTrue(index.search("密码忘了", null).isEmpty());
        assertTrue(index.search("如何申请开票", null).size() == 1);
    }

    @Test
    void exactQuestionBeatsPartialMatch() {
        TenantIndex index = new TenantIndex(List.of(doc(1L, "如何重置密码", 0),
                doc(2L, "如何重置密码并绑定手机", 0)));

        double exact = index.search("如何重置密码", null).stream()
                .filter(item -> item.entry().faqId() == 1L)
                .mapToDouble(TenantIndex.Scored::score)
                .max().orElse(0);
        double partial = index.search("如何重置密码", null).stream()
                .filter(item -> item.entry().faqId() == 2L)
                .mapToDouble(TenantIndex.Scored::score)
                .max().orElse(0);

        assertEquals(1.0, exact, 1e-9);
        assertTrue(partial < exact);
    }

    @Test
    void weightIsClampedToHundredSoItCannotDominate() {
        // 用部分命中而非完全相同：归一化后完全相同的两串直接给 1.0，权重无从体现
        double atHundred = bestScore(new TenantIndex(List.of(doc(1L, "如何重置企业邮箱密码", 100))), "重置密码");
        double atFiveHundred = bestScore(new TenantIndex(List.of(doc(1L, "如何重置企业邮箱密码", 500))), "重置密码");
        double negative = bestScore(new TenantIndex(List.of(doc(1L, "如何重置企业邮箱密码", -30))), "重置密码");

        assertEquals(atHundred, atFiveHundred, 1e-9, "越界权重按 100 收敛");
        assertTrue(negative < atHundred);
        assertTrue(atHundred - negative <= 0.01 + 1e-9, "权重带来的差异不超过 1%");
    }

    @Test
    void searchFiltersByCategoryWhenGiven() {
        FaqDoc other = new FaqDoc(2L, 1L, "如何重置密码", "答案2", FaqDoc.AnswerType.TEXT, 9L,
                List.of(), List.of(), 50, FaqDoc.Status.PUBLISHED);
        TenantIndex index = new TenantIndex(List.of(doc(1L, "如何重置密码", 50), other));

        assertEquals(1, index.search("如何重置密码", 9L).size());
        assertEquals(2, index.search("如何重置密码", null).size());
    }

    @Test
    void longNaturalQuestionStillClearsDefaultThreshold() {
        // 长问句与库内问句共用主题词（入职、材料），只差问句骨架，应该过 0.35 默认阈值
        TenantIndex index = new TenantIndex(List.of(
                doc(1L, "入职需要哪些材料", 0),
                doc(2L, "报销单提交后多久到账", 0),
                doc(3L, "年假可以跨年使用吗", 0)));

        assertTrue(bestScore(index, "入职要带什么材料") >= 0.35,
                "长问句应命中同主题 FAQ，实际 " + bestScore(index, "入职要带什么材料"));
        assertTrue(bestScore(index, "年假可以跨年吗") >= 0.35,
                "去掉问句骨架后应命中，实际 " + bestScore(index, "年假可以跨年吗"));
    }

    @Test
    void unrelatedTopicsStayBelowThreshold() {
        TenantIndex index = new TenantIndex(List.of(
                doc(1L, "报销单提交后多久到账", 0),
                doc(2L, "年假可以跨年使用吗", 0)));

        assertTrue(bestScore(index, "工资什么时候发") < 0.35,
                "发薪与报销是两个主题，不该互相命中，实际 " + bestScore(index, "工资什么时候发"));
        assertTrue(bestScore(index, "社保怎么交") < 0.35,
                "无关问题不该命中，实际 " + bestScore(index, "社保怎么交"));
    }

    @Test
    void questionFrameDifferenceIs_ExactMatch() {
        TenantIndex index = new TenantIndex(List.of(doc(1L, "忘记密码怎么办", 0)));

        assertEquals(1.0, bestScore(index, "忘记密码"), 1e-9,
                "只有问句骨架不同，归一化后应视为同一条");
    }
}
