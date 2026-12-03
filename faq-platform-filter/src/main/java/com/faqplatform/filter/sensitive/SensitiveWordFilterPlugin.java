package com.faqplatform.filter.sensitive;

import com.faqplatform.core.model.FilterDecision;
import com.faqplatform.core.spi.FilterPlugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;

/**
 * 敏感词过滤器。
 * <p>当前为包含匹配（词库量级小），词库上千后替换为 DFA/Trie 实现，接口不变。</p>
 */
public class SensitiveWordFilterPlugin implements FilterPlugin {

    private static final Logger log = LoggerFactory.getLogger(SensitiveWordFilterPlugin.class);

    private final List<String> words;

    public SensitiveWordFilterPlugin(List<String> words) {
        this.words = words == null ? List.of() : words.stream()
                .filter(word -> word != null && !word.isBlank())
                .map(word -> word.trim().toLowerCase(Locale.ROOT))
                .toList();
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
        return !words.isEmpty();
    }

    @Override
    public FilterDecision check(Long tenantId, String text) {
        if (text == null || text.isEmpty()) {
            return FilterDecision.pass(text);
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String word : words) {
            if (lower.contains(word)) {
                log.info("[tenant={}] 命中敏感词", tenantId);
                return FilterDecision.block("命中敏感词");
            }
        }
        return FilterDecision.pass(text);
    }
}
