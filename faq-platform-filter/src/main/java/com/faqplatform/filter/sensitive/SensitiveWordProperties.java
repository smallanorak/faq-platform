package com.faqplatform.filter.sensitive;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 敏感词过滤配置。
 *
 * <p>词表有两种来源，文件优先：{@code wordsFile} 指向 UTF-8 文本（每行一词，空行与 # 注释忽略），
 * 运行期按修改时间热加载；没有配置文件时用内联 {@code words}。私有化交付把文件挂进容器即可，
 * 不需要重新打包，这是把词表放在 jar 外部的原因。</p>
 *
 * @param enabled   是否启用
 * @param wordsFile 外部词表文件路径；为空表示不启用文件来源
 * @param piiMask   是否对手机号、身份证、银行卡、邮箱等个人信息自动打码
 * @param words     内联词表，文件未配置或读取失败时使用
 */
@ConfigurationProperties(prefix = "faq.filter.sensitive")
public record SensitiveWordProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("") String wordsFile,
        @DefaultValue("true") boolean piiMask,
        @DefaultValue List<String> words) {}
