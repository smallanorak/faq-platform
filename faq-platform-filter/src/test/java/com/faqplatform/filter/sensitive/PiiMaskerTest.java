package com.faqplatform.filter.sensitive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PiiMaskerTest {

    @Test
    @DisplayName("手机号保留前三后四，其余打码")
    void masksMobile() {
        PiiMasker.Result result = PiiMasker.mask("我的手机号 13812345678，打不通发短信");
        assertEquals("我的手机号 138****5678，打不通发短信", result.text());
        assertEquals(1, result.count());
    }

    @Test
    @DisplayName("18 位身份证保留前六后四")
    void masksIdCard() {
        PiiMasker.Result result = PiiMasker.mask("身份证 110101199003072316 到期了");
        assertEquals("身份证 110101********2316 到期了", result.text());
    }

    @Test
    @DisplayName("邮箱只保留首字符与域名")
    void masksEmail() {
        PiiMasker.Result result = PiiMasker.mask("发到 zhangsan@example.com 就行");
        assertTrue(result.text().startsWith("发到 z***@example.com"), result.text());
    }

    @Test
    @DisplayName("通过 Luhn 的卡号打码，业务单号不动")
    void masksBankCardButKeepsOrderNo() {
        // 4111 1111 1111 1111 是通行测试卡号，能过 Luhn
        assertTrue(PiiMasker.mask("卡号 4111111111111111").text().contains("****"));
        // 20 位业务单号过不了 Luhn，保持原样
        String orderNo = "SO2026120800000012345";
        assertEquals("单号 " + orderNo, PiiMasker.mask("单号 " + orderNo).text());
    }

    @Test
    @DisplayName("座机区号保留，中间段打码")
    void masksLandline() {
        PiiMasker.Result result = PiiMasker.mask("公司电话 0532-88886666");
        assertEquals("公司电话 0532-***6666", result.text());
    }

    @Test
    @DisplayName("没有个人信息时原样返回，计数为 0")
    void keepsPlainText() {
        PiiMasker.Result result = PiiMasker.mask("库存怎么查");
        assertEquals("库存怎么查", result.text());
        assertEquals(0, result.count());
    }

    @Test
    @DisplayName("空文本不抛异常")
    void handlesEmpty() {
        assertEquals(0, PiiMasker.mask("").count());
        assertEquals(0, PiiMasker.mask(null).count());
    }

    @Test
    @DisplayName("Luhn 校验挡住长度对但校验位错的号码")
    void luhnRejectsInvalid() {
        assertTrue(PiiMasker.luhn("4111111111111111"));
        assertFalse(PiiMasker.luhn("4111111111111112"));
        assertFalse(PiiMasker.luhn("123"));
        assertFalse(PiiMasker.luhn("12345678901234567890"));
    }

    @Test
    @DisplayName("插件关闭 PII 打码后号码原样通过")
    void pluginCanDisablePii() {
        SensitiveWordFilterPlugin plugin = new SensitiveWordFilterPlugin(
                java.util.List.of(), null, 0L, null, false);
        assertEquals("手机 13812345678", plugin.check(1L, "手机 13812345678").text());

        SensitiveWordFilterPlugin on = new SensitiveWordFilterPlugin(
                java.util.List.of(), null, 0L, null, true);
        assertEquals("手机 138****5678", on.check(1L, "手机 13812345678").text());
    }
}