package com.faqplatform.core.id;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * 进程级雪花 ID 入口：全应用共用一个生成器，节点号在启动时确定一次。
 * <p>实例标识优先级：系统属性 {@code faq.instance-id} → 环境变量 {@code FAQ_INSTANCE_ID}
 * → {@code 主机名-PID}。容器部署时主机名通常已唯一，但多副本同主机（或需要可预测的
 * 节点号）时应显式配置数字。</p>
 */
public final class SnowflakeIds {

    private static final String INSTANCE_ID = resolveInstanceId();

    private static final SnowflakeIdGenerator GENERATOR =
            new SnowflakeIdGenerator(SnowflakeIdGenerator.nodeIdOf(INSTANCE_ID));

    private SnowflakeIds() {
    }

    public static long next() {
        return GENERATOR.nextId();
    }

    public static String nextString() {
        return GENERATOR.nextIdString();
    }

    /** 当前实例标识，用于集群广播去重与日志定位。 */
    public static String instanceId() {
        return INSTANCE_ID;
    }

    public static long nodeId() {
        return GENERATOR.nodeId();
    }

    private static String resolveInstanceId() {
        String configured = System.getProperty("faq.instance-id");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("FAQ_INSTANCE_ID");
        }
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        return hostName() + "-" + ProcessHandle.current().pid();
    }

    private static String hostName() {
        try {
            String name = InetAddress.getLocalHost().getHostName();
            return name == null || name.isBlank() ? "unknown" : name;
        } catch (UnknownHostException ex) {
            return "unknown";
        }
    }
}
