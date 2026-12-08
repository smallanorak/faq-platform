package com.faqplatform.filter.sensitive;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 个人信息（PII）脱敏。
 *
 * <p>词表命中只能挡住"写死的词"，挡不住真实号码：用户把手机号、身份证、银行卡号打进问题里，
 * 这些内容会进日志、进会话落库、进模型提示词，属于典型的合规风险。这里按常见个人敏感信息
 * 形态做正则识别并打码，形态沿用业界通行做法——手机号保留前三后四、身份证保留前六后四、
 * 银行卡保留前四后四、邮箱保留首字符与域名。</p>
 *
 * <p>银行卡 16–19 位数字容易和业务单号混淆，所以只认通过 Luhn 校验的号码，宁可漏打不可错打：
 * 把一笔订单号打成 **** 比漏打一个卡号更影响可用性，而单号本身不是个人敏感信息。</p>
 */
public final class PiiMasker {

    /** 手机号：11 位、以 13–19 开头，前后不能紧邻数字（避免从长串里截取）。 */
    private static final Pattern MOBILE = Pattern.compile("(?<!\\d)(1[3-9]\\d)(\\d{4})(\\d{4})(?!\\d)");

    /** 18 位身份证：前六位地区码 + 8 位生日 + 4 位顺序码与校验位。 */
    private static final Pattern ID_CARD = Pattern.compile(
            "(?<![0-9A-Za-z])([1-9]\\d{5})((?:18|19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01]))"
                    + "(\\d{3}[\\dXx])(?![0-9A-Za-z])");

    /**
     * 银行卡：16–19 位数字，允许每 4 位之间有空格或短横线。
     * 前后都必须是非字母数字，否则会从「SO2026…」这种带前缀的单号里截一段出来。
     */
    private static final Pattern BANK_CARD = Pattern.compile("(?<![0-9A-Za-z])(?:\\d[ -]?){15,18}\\d(?![0-9A-Za-z])");

    /** 邮箱。 */
    private static final Pattern EMAIL =
            Pattern.compile("(?<![A-Za-z0-9._%+-])([A-Za-z0-9])[A-Za-z0-9._%+-]*@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})");

    /** 座机：区号 3–4 位 + 7–8 位，允许短横线。 */
    private static final Pattern LANDLINE = Pattern.compile("(?<!\\d)(0\\d{2,3})[- ]?(\\d{3,4})(\\d{4})(?!\\d)");

    private PiiMasker() {}

    /**
     * 脱敏结果。
     *
     * @param text  脱敏后的文本；无命中时原样返回同一个实例
     * @param count 打码处数，便于日志统计
     */
    public record Result(String text, int count) {}

    /** 对文本中所有可识别的个人信息打码。 */
    public static Result mask(String text) {
        if (text == null || text.isEmpty()) {
            return new Result(text, 0);
        }
        Mutable m = new Mutable(text, 0);
        m.replaceAll(EMAIL, matcher -> matcher.group(1) + "***@" + matcher.group(2));
        m.replaceAll(ID_CARD, matcher -> matcher.group(1) + "********" + matcher.group(3));
        m.replaceAll(BANK_CARD, matcher -> {
            if (!luhn(matcher.group().replace(" ", "").replace("-", ""))) {
                return matcher.group();
            }
            String digits = matcher.group().replace(" ", "").replace("-", "");
            return digits.substring(0, 4) + " **** **** " + digits.substring(digits.length() - 4);
        });
        m.replaceAll(MOBILE, matcher -> matcher.group(1) + "****" + matcher.group(3));
        m.replaceAll(LANDLINE, matcher -> matcher.group(1) + "-" + "***" + matcher.group(3));
        return new Result(m.text, m.count);
    }

    /** Luhn 校验：卡号合法才打码，业务单号基本过不了。 */
    static boolean luhn(String digits) {
        if (digits == null || digits.length() < 12 || digits.length() > 19) {
            return false;
        }
        int sum = 0;
        boolean doubleIt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            char c = digits.charAt(i);
            if (!Character.isDigit(c)) {
                return false;
            }
            int value = c - '0';
            if (doubleIt) {
                value *= 2;
                if (value > 9) {
                    value -= 9;
                }
            }
            sum += value;
            doubleIt = !doubleIt;
        }
        return sum % 10 == 0;
    }

    /** 可变的替换包装：每替换一次累加计数，避免为统计再扫一遍。 */
    private static final class Mutable {
        private String text;
        private int count;

        private Mutable(String text, int count) {
            this.text = text;
            this.count = count;
        }

        private void replaceAll(Pattern pattern, java.util.function.Function<Matcher, String> replacer) {
            Matcher matcher = pattern.matcher(text);
            StringBuilder out = new StringBuilder(text.length());
            boolean changed = false;
            while (matcher.find()) {
                String replacement = replacer.apply(matcher);
                matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
                if (!replacement.equals(matcher.group())) {
                    count++;
                    changed = true;
                }
            }
            if (changed) {
                matcher.appendTail(out);
                text = out.toString();
            }
        }
    }
}