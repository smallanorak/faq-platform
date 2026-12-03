package com.faqplatform.core.id;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnowflakeIdGeneratorTest {

    @Test
    void idsAreMonotonicAndUnique() {
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(7L);
        Set<Long> seen = new HashSet<>();
        long previous = Long.MIN_VALUE;
        for (int i = 0; i < 20_000; i++) {
            long id = generator.nextId();
            assertTrue(id > previous, "雪花 ID 必须严格递增");
            previous = id;
            assertTrue(seen.add(id), "同节点生成的 ID 不能重复");
        }
    }

    @Test
    void idEncodesCurrentTime() {
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(1L);
        long before = System.currentTimeMillis();
        long id = generator.nextId();
        long after = System.currentTimeMillis();

        long timestamp = SnowflakeIdGenerator.timestampOf(id);
        assertTrue(timestamp >= before - 1 && timestamp <= after + 1,
                "从 ID 还原的时间应落在生成时刻附近，实际=" + timestamp);
    }

    @Test
    void differentNodesDoNotCollide() {
        SnowflakeIdGenerator left = new SnowflakeIdGenerator(1L);
        SnowflakeIdGenerator right = new SnowflakeIdGenerator(2L);

        assertTrue(left.nextId() != right.nextId());
    }

    @Test
    void nodeIdParsesNumbersAndHashesNames() {
        assertEquals(3L, SnowflakeIdGenerator.nodeIdOf("3"));
        assertEquals(0L, SnowflakeIdGenerator.nodeIdOf(null));
        assertEquals(0L, SnowflakeIdGenerator.nodeIdOf("  "));
        assertEquals(5000L % 1024L, SnowflakeIdGenerator.nodeIdOf("5000"));
        long first = SnowflakeIdGenerator.nodeIdOf("app-2");
        assertEquals(first, SnowflakeIdGenerator.nodeIdOf("app-2"), "同名实例必须得到同一个节点号");
        assertTrue(first >= 0 && first <= SnowflakeIdGenerator.MAX_NODE_ID);
    }

    @Test
    void nodeIdOutOfRangeRejected() {
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(-1L));
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(1024L));
    }

    @Test
    void nextIdStringIsNumeric() {
        String id = new SnowflakeIdGenerator(5L).nextIdString();
        assertTrue(id.matches("\\d{15,20}"), "雪花 ID 应为 19 位左右的十进制数字，实际=" + id);
    }
}
