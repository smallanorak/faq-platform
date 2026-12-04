package com.faqplatform.filter.sensitive;

import com.faqplatform.core.model.FilterDecision;
import com.faqplatform.core.spi.FilterPlugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;

/**
 * 敏感词过滤器。
 *
 * <p>词表可以来自配置内联列表，也可以来自外部文件（{@code faq.filter.sensitive.words-file}）。
 * 文件来源按修改时间热加载：默认每 5 秒最多 stat 一次磁盘，
 * 命中变化才真正重读，因此运营改词不需要重启，也不会把磁盘 IO 打到每个请求上。</p>
 *
 * <p>当前为包含匹配（词库量级小），词库上千后替换为 DFA/Trie 实现，接口不变。</p>
 */
public class SensitiveWordFilterPlugin implements FilterPlugin {

    private static final Logger log = LoggerFactory.getLogger(SensitiveWordFilterPlugin.class);

    /** 文件词表的检查间隔：5 秒足够覆盖"运营改完词立刻验证"的场景，又不会每请求都碰磁盘。 */
    private static final long DEFAULT_RELOAD_CHECK_MILLIS = 5_000L;

    /** 内联词表，文件不可用时始终可回落。 */
    private final List<String> inlineWords;
    /** 外部词表路径；null 表示只用内联词表。 */
    private final Path wordsFile;
    /** 磁盘 stat 的最小间隔；测试注入 0 以便立即观察变更。 */
    private final long reloadCheckMillis;

    /** 当前生效词表，读多写少，用 volatile 保证切换原子可见。 */
    private volatile List<String> activeWords;
    private volatile long lastCheckAt;
    private volatile long lastLoadedMtime = Long.MIN_VALUE;
    /** 文件当前是否可读；不可读时继续沿用上一份词表，只是来源不再算作文件。 */
    private volatile boolean fileReadable;

    public SensitiveWordFilterPlugin(List<String> words) {
        this(words, null);
    }

    public SensitiveWordFilterPlugin(List<String> words, String wordsFile) {
        this(words, wordsFile, DEFAULT_RELOAD_CHECK_MILLIS);
    }

    /** 可见性放宽到包级：仅供测试把检查间隔压到 0，生产走上面两个构造器。 */
    SensitiveWordFilterPlugin(List<String> words, String wordsFile, long reloadCheckMillis) {
        this.inlineWords = normalize(words);
        this.wordsFile = (wordsFile == null || wordsFile.isBlank()) ? null : Paths.get(wordsFile.trim());
        this.reloadCheckMillis = Math.max(0L, reloadCheckMillis);
        this.activeWords = this.inlineWords;
        if (this.wordsFile != null) {
            reload(true);
        }
    }

    @Override
    public String name() {
        return "sensitive-word";
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public boolean enabled() {
        return !currentWords().isEmpty();
    }

    @Override
    public FilterDecision check(Long tenantId, String text) {
        if (text == null || text.isEmpty()) {
            return FilterDecision.pass(text);
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String word : currentWords()) {
            if (lower.contains(word)) {
                log.info("[tenant={}] 命中敏感词", tenantId);
                return FilterDecision.block("命中敏感词");
            }
        }
        return FilterDecision.pass(text);
    }

    /** 当前词表来源，便于排障：inline 表示没启用文件或文件读不到，file 来源会带上路径。 */
    public String wordSource() {
        boolean fromFile = wordsFile != null && fileReadable && lastLoadedMtime != Long.MIN_VALUE;
        String origin = fromFile ? wordsFile.toString() : "inline";
        return origin + "(" + activeWords.size() + ")";
    }

    private List<String> currentWords() {
        reload(false);
        return activeWords;
    }

    /**
     * 按需重载文件词表。
     *
     * @param force true 表示构造期首次加载，忽略间隔与 mtime 相同判断
     */
    private void reload(boolean force) {
        if (wordsFile == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && now - lastCheckAt < reloadCheckMillis) {
            return;
        }
        lastCheckAt = now;
        try {
            if (!Files.isRegularFile(wordsFile)) {
                // 只告警一次，避免文件缺失时每个周期刷日志
                if (fileReadable) {
                    log.warn("敏感词文件不存在，继续使用{}条当前词表：{}", activeWords.size(), wordsFile);
                    fileReadable = false;
                }
                return;
            }
            long mtime = Files.getLastModifiedTime(wordsFile).toMillis();
            if (!force && mtime == lastLoadedMtime) {
                fileReadable = true;
                return;
            }
            List<String> loaded = Files.readAllLines(wordsFile, StandardCharsets.UTF_8).stream()
                    .map(String::trim)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .toList();
            activeWords = normalize(loaded);
            lastLoadedMtime = mtime;
            fileReadable = true;
            log.info("敏感词表已加载：{} 条，来源 {}", activeWords.size(), wordsFile);
        } catch (IOException ex) {
            // 读失败不阻断业务：沿用上一份词表，过滤能力降级但不误杀
            fileReadable = false;
            log.warn("读取敏感词文件失败，继续使用{}条当前词表：{}（{}）", activeWords.size(), wordsFile, ex.getMessage());
        }
    }

    private static List<String> normalize(List<String> words) {
        if (words == null) {
            return List.of();
        }
        return words.stream()
                .filter(word -> word != null && !word.isBlank())
                .map(word -> word.trim().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
    }
}
