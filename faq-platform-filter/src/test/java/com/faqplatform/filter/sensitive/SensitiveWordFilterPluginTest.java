package com.faqplatform.filter.sensitive;

import com.faqplatform.core.model.FilterDecision;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 敏感词过滤器：空词库自动停用、命中拦截且不回显原文、大小写不敏感、空文本放行。
 */
class SensitiveWordFilterPluginTest {

    private static SensitiveWordFilterPlugin plugin(String... words) {
        return new SensitiveWordFilterPlugin(Arrays.asList(words));
    }

    @Test
    void emptyWordListDisablesPlugin() {
        assertFalse(plugin().enabled());
        assertFalse(new SensitiveWordFilterPlugin(List.of("  ", "", " ")).enabled());
    }

    @Test
    void nonEmptyWordListEnablesPlugin() {
        SensitiveWordFilterPlugin plugin = plugin(" 代开 ", "刷单");
        assertTrue(plugin.enabled());
        assertEquals("sensitive-word", plugin.name());
        assertEquals(10, plugin.order());
    }

    @Test
    void nullOrEmptyTextPasses() {
        SensitiveWordFilterPlugin plugin = plugin("代开");
        assertTrue(plugin.check(1L, null).allowed());
        assertTrue(plugin.check(1L, "").allowed());
    }

    @Test
    void hitBlocksWithoutEchoingOriginalText() {
        FilterDecision decision = plugin("代开").check(9L, "能帮我代开一张发票吗");
        assertFalse(decision.allowed());
        assertEquals("命中敏感词", decision.reason());
        // 拒绝时 text 必须为空：原文（含敏感词）不得随裁决结果流出
        assertNull(decision.text());
    }

    @Test
    void matchIsCaseInsensitiveAndTrimmed() {
        SensitiveWordFilterPlugin plugin = plugin(" VPN ");
        assertFalse(plugin.check(1L, "怎么连公司vpn").allowed());
        assertFalse(plugin.check(1L, "VPN 怎么配").allowed());
    }

    @Test
    void cleanTextPassesUnchanged() {
        FilterDecision decision = plugin("代开").check(1L, "如何申请账号");
        assertTrue(decision.allowed());
        assertEquals("如何申请账号", decision.text());
        assertNull(decision.reason());
    }
}
