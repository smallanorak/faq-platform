package com.faqplatform.filter.sensitive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.model.FilterDecision;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 敏感词过滤器：空词库自动停用、命中拦截且不回显原文、大小写不敏感、空文本放行；
 * 外部词表文件优先于内联词表，且改文件即可生效（不重启）。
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

    @Test
    void fileWordsOverrideInlineAndSkipCommentsAndBlankLines(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("words.txt");
        Files.writeString(file, "# 注释行不参与匹配\n\n代开\n  刷单  \n", StandardCharsets.UTF_8);

        SensitiveWordFilterPlugin plugin = new SensitiveWordFilterPlugin(List.of("仅内联的词"), file.toString(), 0L);

        assertTrue(plugin.enabled());
        assertFalse(plugin.check(1L, "帮我代开发票").allowed());
        assertFalse(plugin.check(1L, "刷单兼职").allowed());
        // 文件存在时以内联词表为默认值的旧行为必须让位
        assertTrue(plugin.check(1L, "仅内联的词").allowed());
        // 注释行本身不应被当成词
        assertTrue(plugin.check(1L, "这段只是注释").allowed());
        assertTrue(plugin.wordSource().contains("words.txt"));
    }

    @Test
    void missingFileFallsBackToInlineWords(@TempDir Path dir) {
        SensitiveWordFilterPlugin plugin = new SensitiveWordFilterPlugin(
                List.of("代开"), dir.resolve("not-exists.txt").toString(), 0L);

        assertTrue(plugin.enabled());
        assertFalse(plugin.check(1L, "代开一张发票").allowed());
        assertTrue(plugin.wordSource().startsWith("inline"));
    }

    @Test
    void emptyFileDisablesPluginEvenIfInlineWordsExist(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("words.txt");
        Files.writeString(file, "# 只剩注释\n", StandardCharsets.UTF_8);

        SensitiveWordFilterPlugin plugin = new SensitiveWordFilterPlugin(List.of("代开"), file.toString(), 0L);

        // 文件优先：运维把文件清空即等于关掉这个过滤器，不必改配置
        assertFalse(plugin.enabled());
        assertTrue(plugin.check(1L, "代开一张发票").allowed());
    }

    @Test
    void fileChangeTakesEffectWithoutRestart(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("words.txt");
        Files.writeString(file, "代开\n", StandardCharsets.UTF_8);
        SensitiveWordFilterPlugin plugin = new SensitiveWordFilterPlugin(List.of(), file.toString(), 0L);
        assertFalse(plugin.check(1L, "代开").allowed());
        assertTrue(plugin.check(1L, "刷单").allowed());

        Files.writeString(file, "刷单\n", StandardCharsets.UTF_8);
        // mtime 精度在部分文件系统上只有秒级，显式推进一次，避免同一毫秒内改动被判为未变
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 2_000L));

        assertFalse(plugin.check(1L, "刷单").allowed());
        assertTrue(plugin.check(1L, "代开").allowed());
    }

    @Test
    void brokenFileKeepsPreviousWordList(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("words.txt");
        Files.writeString(file, "代开\n", StandardCharsets.UTF_8);
        SensitiveWordFilterPlugin plugin = new SensitiveWordFilterPlugin(List.of(), file.toString(), 0L);

        // 把文件换成目录：读取必然失败，此时应沿用上一份词表而不是清空（清空=静默放行，更危险）
        Files.delete(file);
        Files.createDirectory(file);
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 2_000L));

        assertFalse(plugin.check(1L, "代开").allowed());
    }

    @Test
    void storeEntriesDecideBlockMaskAndWarn() {
        SensitiveWordStore store = tenantId -> List.of(
                new SensitiveWordEntry("坏词", "ILLEGAL", "BLOCK"),
                new SensitiveWordEntry("广告", "AD", "MASK"),
                new SensitiveWordEntry("提示词", "ABUSE", "WARN"));
        SensitiveWordFilterPlugin plugin = new SensitiveWordFilterPlugin(List.of(), null, store);

        assertTrue(plugin.enabled(), "库内词表存在时应启用，即便内联词为空");
        assertFalse(plugin.check(1L, "这是坏词").allowed());

        FilterDecision masked = plugin.check(1L, "加我广告看详情");
        assertTrue(masked.allowed());
        assertEquals("加我***看详情", masked.text());

        assertTrue(plugin.check(1L, "只是提示词").allowed());
    }

    @Test
    void storeFailureFallsBackToInlineWords() {
        SensitiveWordStore broken = tenantId -> {
            throw new IllegalStateException("db down");
        };
        SensitiveWordFilterPlugin plugin = new SensitiveWordFilterPlugin(List.of("代开"), null, broken);

        assertFalse(plugin.check(1L, "代开一张发票").allowed());
        assertTrue(plugin.check(1L, "普通问题").allowed());
    }

    @Test
    void masksPiiByDefaultAndCanBeTurnedOff() {
        SensitiveWordFilterPlugin on = new SensitiveWordFilterPlugin(List.of(), null, 0L, null, true);
        assertEquals("手机 138****5678", on.check(1L, "手机 13812345678").text());

        SensitiveWordFilterPlugin off = new SensitiveWordFilterPlugin(List.of(), null, 0L, null, false);
        assertEquals("手机 13812345678", off.check(1L, "手机 13812345678").text());
    }

    @Test
    void piiMaskedEvenWhenWordListIsEmpty() {
        // 词库为空时也不能放过号码：打码与是否配了词表无关
        SensitiveWordFilterPlugin plugin = new SensitiveWordFilterPlugin(List.of());
        assertEquals(
                "身份证 110101********2316",
                plugin.check(1L, "身份证 110101199003072316").text());
    }
}
