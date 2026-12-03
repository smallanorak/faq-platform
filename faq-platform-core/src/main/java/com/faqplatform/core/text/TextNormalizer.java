package com.faqplatform.core.text;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 文本归一化：全角转半角、压缩空白、去首尾、英文小写。
 * <p>检索与问题去重必须共用同一实现，否则同一问题会因写法差异产生不同指纹。</p>
 */
public final class TextNormalizer {

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private TextNormalizer() {
    }

    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder(raw.length());
        for (char c : raw.toCharArray()) {
            if (c >= '！' && c <= '～') {
                builder.append((char) (c - 0xFEE0));
            } else if (c == '　') {
                builder.append(' ');
            } else {
                builder.append(c);
            }
        }
        return WHITESPACE.matcher(builder.toString().trim()).replaceAll(" ").toLowerCase(Locale.ROOT);
    }
}
