package com.faqplatform.filter.sensitive;

import com.faqplatform.core.model.FilterDecision;
import com.faqplatform.core.spi.FilterPlugin;
import com.faqplatform.core.text.PiiMasker;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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

    /** 内联词表，文件与库都不可用时始终可回落。 */
    private final List<String> inlineWords;
    /** 库内词表（平台模板 ∪ 租户词）；未装配时为 null。 */
    private final SensitiveWordStore store;
    /** 外部词表路径；null 表示只用内联词表。 */
    private final Path wordsFile;
    /** 磁盘 stat 的最小间隔；测试注入 0 以便立即观察变更。 */
    private final long reloadCheckMillis;
    /** 是否对个人信息打码；关掉后只做词表判定。 */
    private final boolean piiMask;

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

    public SensitiveWordFilterPlugin(List<String> words, String wordsFile, SensitiveWordStore store) {
        this(words, wordsFile, DEFAULT_RELOAD_CHECK_MILLIS, store, true);
    }

    /** PII 打码开关由配置决定：默认开启，关闭后只走词表判定。 */
    public SensitiveWordFilterPlugin(
            List<String> words, String wordsFile, SensitiveWordStore store, boolean piiMask) {
        this(words, wordsFile, DEFAULT_RELOAD_CHECK_MILLIS, store, piiMask);
    }

    /** 可见性放宽到包级：仅供测试把检查间隔压到 0，生产走上面几个构造器。 */
    SensitiveWordFilterPlugin(List<String> words, String wordsFile, long reloadCheckMillis) {
        this(words, wordsFile, reloadCheckMillis, null, true);
    }

    SensitiveWordFilterPlugin(List<String> words, String wordsFile, long reloadCheckMillis, SensitiveWordStore store) {
        this(words, wordsFile, reloadCheckMillis, store, true);
    }

    SensitiveWordFilterPlugin(
            List<String> words,
            String wordsFile,
            long reloadCheckMillis,
            SensitiveWordStore store,
            boolean piiMask) {
        this.piiMask = piiMask;
        this.store = store;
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
        // 库内词表按租户变化，启停不能只看内联词表
        return store != null || !currentWords().isEmpty();
    }

    @Override
    public FilterDecision check(Long tenantId, String text) {
        if (text == null || text.isEmpty()) {
            return FilterDecision.pass(text);
        }
        List<SensitiveWordEntry> entries = effectiveEntries(tenantId);
        if (entries.isEmpty()) {
            // 没有词也要打码：真实号码泄露和词表是否为空无关
            return FilterDecision.pass(maskPii(tenantId, text));
        }
        String masked = text;
        for (SensitiveWordEntry entry : entries) {
            if (!containsIgnoreCase(masked, entry.word())) {
                continue;
            }
            if ("MASK".equals(entry.action())) {
                masked = Pattern.compile(Pattern.quote(entry.word()), Pattern.CASE_INSENSITIVE)
                        .matcher(masked)
                        .replaceAll("***");
                log.info("[tenant={}] 命中敏感词并脱敏，类别={}", tenantId, entry.category());
                continue;
            }
            if ("WARN".equals(entry.action())) {
                log.warn("[tenant={}] 命中敏感词（仅告警），类别={}", tenantId, entry.category());
                continue;
            }
            log.info("[tenant={}] 命中敏感词，类别={}", tenantId, entry.category());
            return FilterDecision.block("命中敏感词");
        }
        return FilterDecision.pass(maskPii(tenantId, masked));
    }

    /** 个人信息打码；只记条数不记原文，日志本身也不能成为泄露渠道。 */
    private String maskPii(Long tenantId, String text) {
        if (!piiMask || text == null || text.isEmpty()) {
            return text;
        }
        PiiMasker.Result result = PiiMasker.mask(text);
        if (result.count() > 0) {
            log.info("[tenant={}] 命中个人信息 {} 处，已打码", tenantId, result.count());
        }
        return result.text();
    }

    /** 内联/文件词按 BLOCK 处理，库内词保留各自动作；长词优先，避免短词先命中掩盖长词。 */
    private List<SensitiveWordEntry> effectiveEntries(Long tenantId) {
        List<SensitiveWordEntry> entries = new ArrayList<>();
        for (String word : currentWords()) {
            entries.add(new SensitiveWordEntry(word, "ILLEGAL", "BLOCK"));
        }
        if (store != null) {
            try {
                entries.addAll(store.effective(tenantId));
            } catch (RuntimeException ex) {
                // 词库读失败按「没有库内词」处理，保留内联词，避免过滤整体失效
                log.warn("[tenant={}] 读取敏感词库失败，仅使用本地词表", tenantId, ex);
            }
        }
        entries.sort(Comparator.comparingInt(
                        (SensitiveWordEntry entry) -> entry.word().length())
                .reversed());
        return entries;
    }

    private static boolean containsIgnoreCase(String text, String word) {
        return text.toLowerCase(Locale.ROOT).contains(word);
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
