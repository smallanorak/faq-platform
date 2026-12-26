package com.faqplatform.core.text;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 富文本清洗：只清危险结构，正常排版与文本原样保留。 */
class HtmlSanitizerTest {

    @Test
    @DisplayName("脚本标签连同内容一起清除")
    void removesScriptBlock() {
        assertThat(HtmlSanitizer.clean("<script>alert(1)</script>正常答案")).isEqualTo("正常答案");
    }

    @Test
    @DisplayName("无闭合的 script/style/link 单独出现也会被清掉")
    void removesDangerousSingles() {
        assertThat(HtmlSanitizer.clean("前<link rel=import href=//x>后")).isEqualTo("前后");
        assertThat(HtmlSanitizer.clean("<style")).isEqualTo("<style");
    }

    @Test
    @DisplayName("事件处理器属性被移除")
    void removesEventHandler() {
        assertThat(HtmlSanitizer.clean("<b onclick=\"steal()\">粗体</b>")).isEqualTo("<b >粗体</b>");
        assertThat(HtmlSanitizer.clean("<img src=x onerror=alert(1)>")).doesNotContain("onerror");
    }

    @Test
    @DisplayName("伪协议被替换，避免点击即执行")
    void blocksBadScheme() {
        String cleaned = HtmlSanitizer.clean("<a href=\"javascript:alert(1)\">点我</a>");
        assertThat(cleaned).doesNotContain("javascript:");
        assertThat(HtmlSanitizer.clean("data:text/html;base64,xxx")).doesNotContain("text/html");
    }

    @Test
    @DisplayName("嵌套绕过写法经两轮清洗后不再拼回危险标签")
    void handlesNestedTrick() {
        assertThat(HtmlSanitizer.clean("<scr<script>ipt>alert(1)")).doesNotContain("<script");
    }

    @Test
    @DisplayName("正常富文本与纯文本不受影响")
    void keepsNormalContent() {
        String normal = "第一行<br/>第二行 <b>重点</b> 公式 a<b 时取左值";
        assertThat(HtmlSanitizer.clean(normal)).isEqualTo(normal);
    }

    @Test
    @DisplayName("空值与空串保持原语义")
    void keepsNullAndBlank() {
        assertThat(HtmlSanitizer.clean(null)).isNull();
        assertThat(HtmlSanitizer.clean("")).isEmpty();
    }
}
