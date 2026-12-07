package com.faqplatform.core.net;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 接入应用的 IP 访问策略。
 *
 * <p>{@code OFF} 不参与匹配，但配置仍会完成格式校验；{@code OBSERVE} 只给出“本应拒绝”的判断；
 * {@code ENFORCE} 返回拒绝。策略为空且为 {@code ENFORCE} 时等价于拒绝全部。</p>
 */
public record IpPolicy(Mode mode, List<CidrBlock> rules) {

    public static final int MAX_RULES = 50;

    public enum Mode {
        OFF,
        OBSERVE,
        ENFORCE
    }

    public enum Decision {
        ALLOW,
        WOULD_DENY,
        DENY
    }

    public IpPolicy {
        rules = List.copyOf(rules == null ? List.of() : rules);
    }

    public static IpPolicy off() {
        return new IpPolicy(Mode.OFF, List.of());
    }

    public static IpPolicy denyAll() {
        return new IpPolicy(Mode.ENFORCE, List.of());
    }

    /**
     * @param mode  OFF/OBSERVE/ENFORCE，大小写不敏感
     * @param cidrs CIDR 字符串；即使 {@code OFF} 也会校验格式与数量，避免坏配置在切换模式时才暴露
     */
    public static IpPolicy of(String mode, List<String> cidrs) {
        Mode parsed = parseMode(mode);
        List<CidrBlock> blocks = parseCidrs(cidrs);
        // OFF 不参与匹配，但仍先完成校验；规则不保留，避免探测接口展示“关闭模式下的命中项”。
        return new IpPolicy(parsed, parsed == Mode.OFF ? List.of() : blocks);
    }

    private static List<CidrBlock> parseCidrs(List<String> cidrs) {
        if (cidrs == null || cidrs.isEmpty()) {
            return List.of();
        }
        if (cidrs.size() > MAX_RULES) {
            throw new IllegalArgumentException("单个应用最多 " + MAX_RULES + " 条 IP 规则");
        }
        List<CidrBlock> blocks = new ArrayList<>(cidrs.size());
        Set<String> seen = new HashSet<>();
        for (String cidr : cidrs) {
            CidrBlock block = CidrBlock.parse(cidr);
            if (!seen.add(block.canonical())) {
                throw new IllegalArgumentException("重复的 CIDR：" + block.canonical());
            }
            blocks.add(block);
        }
        return List.copyOf(blocks);
    }

    public static Mode parseMode(String mode) {
        if (mode == null || mode.isBlank()) {
            return Mode.OFF;
        }
        try {
            return Mode.valueOf(mode.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("IP 策略只能是 OFF/OBSERVE/ENFORCE：" + mode);
        }
    }

    public Decision evaluate(String clientIp) {
        if (mode == Mode.OFF) {
            return Decision.ALLOW;
        }
        if (clientIp == null || clientIp.isBlank() || matches(clientIp).isEmpty()) {
            return mode == Mode.ENFORCE ? Decision.DENY : Decision.WOULD_DENY;
        }
        return Decision.ALLOW;
    }

    public Optional<String> matches(String clientIp) {
        for (CidrBlock rule : rules) {
            if (rule.matches(clientIp)) {
                return Optional.of(rule.canonical());
            }
        }
        return Optional.empty();
    }

    public boolean hasRules() {
        return !rules.isEmpty();
    }
}
