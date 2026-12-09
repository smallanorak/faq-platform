package com.faqplatform.core.text;

import java.util.ArrayList;
import java.util.List;

/**
 * CSV 读写的最小工具：行内引号转义、按行解析，以及导出时的公式注入防护。
 *
 * <p>批量导入、模板下载、导出都走同一套规则，避免「导出的文件导不回来」。
 * 约定与 Excel 一致：字段含逗号、引号或换行时用双引号包裹，内部引号写成两个引号；
 * 以 {@code #} 开头的行为注释，解析时整行跳过，这样模板里可以写填写说明而不污染数据。</p>
 */
public final class Csv {

    /** UTF-8 BOM：不带 BOM 的 CSV 在中文 Windows 的 Excel 里会显示成乱码。 */
    public static final String BOM = "\uFEFF";

    /** Excel 会把以这些字符开头的单元格当公式执行，导出前要加前缀打断。 */
    private static final String FORMULA_PREFIX = "=+-@";

    private Csv() {}

    /** 单个字段：需要时才加引号，让模板读起来接近手写文本。 */
    public static String text(String value) {
        if (value == null) {
            return "";
        }
        boolean quote = value.indexOf(',') >= 0
                || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0
                || value.indexOf('\r') >= 0;
        if (!quote) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    /**
     * 导出到表格软件时的单元格：在 {@link #text(String)} 基础上挡掉公式注入。
     *
     * <p>用户把 {@code =HYPERLINK(...)} 写进问题或答案，导出成 CSV 后被 Excel 打开会真的执行，
     * 属于典型的 CSV 注入。这里给这类开头加一个单引号，表格软件会当纯文本显示，
     * 代价是这一格原文前面多一个引号——对以这五个符号开头的问答可接受。</p>
     */
    public static String guard(String value) {
        if (value == null || value.isEmpty()) {
            return text(value);
        }
        char first = value.charAt(0);
        if (FORMULA_PREFIX.indexOf(first) >= 0 || first == '\t' || first == '\r') {
            return text("'" + value);
        }
        return text(value);
    }

    /** 拼一行：字段按序转义后用逗号连接，不含换行。 */
    public static String line(String... cells) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(text(cells[i]));
        }
        return builder.toString();
    }

    /** 注释行：模板里的填写说明，导入时被忽略。 */
    public static String comment(String text) {
        return "# " + text;
    }

    /** 是否是注释行或空行。 */
    public static boolean ignorable(String line) {
        if (line == null) {
            return true;
        }
        String trimmed = line.replace(BOM, "").trim();
        return trimmed.isEmpty() || trimmed.startsWith("#");
    }

    /**
     * 解析一行 CSV。引号未闭合属于格式错误，抛 {@link IllegalArgumentException} 由调用方归到行级错误里。
     */
    public static List<String> parse(String line) {
        List<String> cells = new ArrayList<>();
        if (line == null) {
            return cells;
        }
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        current.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    current.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                cells.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        if (quoted) {
            throw new IllegalArgumentException("引号未闭合");
        }
        cells.add(current.toString());
        return cells;
    }
}
