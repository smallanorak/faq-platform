package com.faqplatform.core.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * CSV 工具：模板与导入共用同一套转义与解析规则。
 */
class CsvTest {

    @Test
    void textQuotesOnlyWhenNeeded() {
        assertEquals("普通文本", Csv.text("普通文本"));
        assertEquals("\"含,逗号\"", Csv.text("含,逗号"));
        assertEquals("\"说\"\"你好\"\"\"", Csv.text("说\"你好\""));
    }

    @Test
    void parseHandlesQuotesAndCommas() {
        assertEquals(List.of("a", "b"), Csv.parse("a,b"));
        assertEquals(List.of("含,逗号", "b"), Csv.parse("\"含,逗号\",b"));
        assertEquals(List.of("a\"b", ""), Csv.parse("\"a\"\"b\","));
        assertThrows(IllegalArgumentException.class, () -> Csv.parse("\"未闭合,b"));
    }

    @Test
    void commentAndBlankLinesAreIgnorable() {
        assertTrue(Csv.ignorable("# 填写说明"));
        assertTrue(Csv.ignorable("   "));
        assertTrue(Csv.ignorable("\uFEFF"));
        assertTrue(Csv.ignorable(null));
        assertFalse(Csv.ignorable("最便宜,AD,MASK"));
    }

    @Test
    void guardBreaksFormulaInjection() {
        assertEquals("'=1+1", Csv.guard("=1+1"));
        assertEquals("'+86", Csv.guard("+86"));
        assertEquals("'-1", Csv.guard("-1"));
        assertEquals("'@user", Csv.guard("@user"));
        // 普通文本不受影响
        assertEquals("怎么创建订单", Csv.guard("怎么创建订单"));
        assertEquals("\"a,b\"", Csv.guard("a,b"), "含逗号仍需引号，但不加公式前缀");
        assertEquals("\"'=1,2\"", Csv.guard("=1,2"), "先加前缀再转义，两件事不能互相覆盖");
    }

    @Test
    void roundTripKeepsContent() {
        String original = "他说\"这样\"可以, 真的";
        assertEquals(List.of(original), Csv.parse(Csv.text(original)));
    }
}
