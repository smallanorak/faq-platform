package com.faqplatform.core.text;

import java.util.regex.Pattern;

/**
 * 富文本入库前的危险内容清洗。
 *
 * <p>FAQ 答案允许带少量排版标签（{@code <br>}、{@code <b>} 等），但答案会原样回显给调用方与前台页面，
 * 之前 {@code <script>alert(1)</script>} 会连同标签一起入库、再原样返回，构成存储型 XSS 的入口。</p>
 *
 * <p>这里采用白名单之外的「定点清除」策略：移除可执行标签及其内容、去掉事件处理器属性、
 * 拆掉 {@code javascript:} 一类的伪协议。不清洗其余正常文本，避免误伤答案里的代码片段与数学符号。</p>
 *
 * <p>本类只做纵深防御的第一层，前端渲染仍需转义——两层都要有，不能只依赖其中一层。</p>
 */
public final class HtmlSanitizer {

    /** 成对出现且内容必须一起删除的标签。 */
    private static final Pattern DANGEROUS_BLOCK = Pattern.compile(
            "(?is)<\\s*(script|style|iframe|object|embed|noscript|template)\\b[^>]*>.*?<\\s*/\\s*\\1\\s*>");

    /** 无需闭合、单独出现即危险（或可引入外部资源）的标签。 */
    private static final Pattern DANGEROUS_SINGLE = Pattern.compile(
            "(?is)<\\s*/?\\s*(script|style|iframe|object|embed|noscript|template|link|meta|base)\\b[^>]*>");

    /** on* 事件处理器属性，值可带引号也可不带。 */
    private static final Pattern EVENT_HANDLER = Pattern.compile(
            "(?i)\\son[a-z]{3,}\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)");

    /** 伪协议：javascript:/vbscript:，以及 data:text/html。 */
    private static final Pattern BAD_SCHEME = Pattern.compile(
            "(?i)(javascript|vbscript)\\s*:");

    private static final Pattern DATA_HTML = Pattern.compile("(?i)data\\s*:\\s*text/html");

    private HtmlSanitizer() {}

    /**
     * 清洗一段可能含 HTML 的文本。
     *
     * @param raw 原始内容，可为 null
     * @return 消毒后的内容；入参为 null 时返回 null，保持空值语义
     */
    public static String clean(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String out = raw;
        // 反复两轮：嵌套写法（<scr<script>ipt>）清一轮后会重新拼出危险标签
        for (int i = 0; i < 2; i++) {
            out = DANGEROUS_BLOCK.matcher(out).replaceAll("");
            out = DANGEROUS_SINGLE.matcher(out).replaceAll("");
            out = EVENT_HANDLER.matcher(out).replaceAll(" ");
            out = BAD_SCHEME.matcher(out).replaceAll("blocked:");
            out = DATA_HTML.matcher(out).replaceAll("blocked:");
        }
        return out;
    }
}
