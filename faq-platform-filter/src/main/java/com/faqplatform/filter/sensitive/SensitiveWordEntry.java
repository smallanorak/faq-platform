package com.faqplatform.filter.sensitive;

/**
 * 一条生效中的敏感词。
 *
 * @param word     归一化后的词（小写、去空白）
 * @param category 类别：ILLEGAL/POLITICAL/PORN/VIOLENCE/ABUSE/INSULT/AD/PRIVACY
 * @param action   BLOCK/MASK/WARN；ALLOW 不会出现在生效词表里
 */
public record SensitiveWordEntry(String word, String category, String action) {}
