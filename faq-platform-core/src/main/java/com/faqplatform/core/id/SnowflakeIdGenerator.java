package com.faqplatform.core.id;

/**
 * 雪花 ID 生成器：41 位毫秒时间戳 + 10 位节点 + 12 位序列。
 * <p>相比 UUID：长度从 32 位十六进制降到 19 位十进制、天然按时间递增（写日志、排序、
 * 按时间范围查都友好），且不依赖随机数，不会出现"同一毫秒两条记录顺序颠倒"。</p>
 * <p>节点号（0–1023）必须全局唯一，否则两个实例在同一毫秒可能生成相同 ID。
 * 多实例部署时给每台机器不同的 {@code FAQ_INSTANCE_ID}。</p>
 */
public final class SnowflakeIdGenerator {

    /** 自定义纪元 2024-01-01T00:00:00Z：把可用年限从 69 年延长到 2093 年左右。 */
    public static final long EPOCH = 1704067200000L;

    private static final long NODE_BITS = 10L;
    private static final long SEQUENCE_BITS = 12L;
    public static final long MAX_NODE_ID = ~(-1L << NODE_BITS);
    private static final long MAX_SEQUENCE = ~(-1L << SEQUENCE_BITS);
    private static final long NODE_SHIFT = SEQUENCE_BITS;
    private static final long TIMESTAMP_SHIFT = SEQUENCE_BITS + NODE_BITS;

    /** 容忍的时钟回拨：小于该值自旋等待，超过则拒绝生成，宁可报错也不发重复 ID。 */
    private static final long MAX_BACKWARD_MS = 5L;

    private final long nodeId;

    private long lastTimestamp = -1L;
    private long sequence = 0L;

    public SnowflakeIdGenerator(long nodeId) {
        if (nodeId < 0 || nodeId > MAX_NODE_ID) {
            throw new IllegalArgumentException("节点号必须在 0–" + MAX_NODE_ID + " 之间，当前：" + nodeId);
        }
        this.nodeId = nodeId;
    }

    public synchronized long nextId() {
        long now = System.currentTimeMillis();
        if (now < lastTimestamp) {
            long backward = lastTimestamp - now;
            if (backward > MAX_BACKWARD_MS) {
                throw new IllegalStateException("系统时钟回拨 " + backward + "ms，拒绝生成 ID，请检查时钟同步");
            }
            now = await(lastTimestamp);
        }
        if (now == lastTimestamp) {
            sequence = (sequence + 1) & MAX_SEQUENCE;
            if (sequence == 0) {
                // 当前毫秒的 4096 个序列用尽，等到下一毫秒
                now = await(lastTimestamp + 1);
            }
        } else {
            sequence = 0L;
        }
        lastTimestamp = now;
        return ((now - EPOCH) << TIMESTAMP_SHIFT) | (nodeId << NODE_SHIFT) | sequence;
    }

    public String nextIdString() {
        return Long.toString(nextId());
    }

    public long nodeId() {
        return nodeId;
    }

    /** 从雪花 ID 还原生成时间（毫秒），用于排查与按时间回溯。 */
    public static long timestampOf(long id) {
        return (id >> TIMESTAMP_SHIFT) + EPOCH;
    }

    private static long await(long target) {
        long now = System.currentTimeMillis();
        while (now < target) {
            Thread.onSpinWait();
            now = System.currentTimeMillis();
        }
        return now;
    }

    /**
     * 从实例标识解析节点号。纯数字直接取模（多实例部署推荐显式配置数字），
     * 其它字符串（如主机名）取哈希。
     */
    public static long nodeIdOf(String instance) {
        if (instance == null || instance.isBlank()) {
            return 0L;
        }
        String trimmed = instance.trim();
        boolean digits = trimmed.chars().allMatch(c -> c >= '0' && c <= '9');
        if (digits && trimmed.length() <= 18) {
            return Math.floorMod(Long.parseLong(trimmed), MAX_NODE_ID + 1);
        }
        return Math.floorMod(trimmed.hashCode(), (int) (MAX_NODE_ID + 1));
    }
}
