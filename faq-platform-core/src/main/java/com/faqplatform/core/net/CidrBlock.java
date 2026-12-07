package com.faqplatform.core.net;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;

/**
 * IPv4/IPv6 CIDR 块。
 *
 * <p>只接受 IP 字面量与 CIDR 前缀，不做 DNS 解析；构造时把主机位清零，
 * 因此 {@code 10.0.0.7/24} 与 {@code 10.0.0.0/24} 视为同一规则。</p>
 */
public final class CidrBlock {

    private static final int MAX_PREFIX_V4 = 32;

    private static final int MAX_PREFIX_V6 = 128;

    private final byte[] network;

    private final int prefix;

    private final String canonical;

    private CidrBlock(byte[] network, int prefix) {
        this.network = network;
        this.prefix = prefix;
        this.canonical = toCanonical(network) + "/" + prefix;
    }

    public static CidrBlock parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("CIDR 不能为空");
        }
        String value = raw.trim();
        int slash = value.lastIndexOf('/');
        if (slash <= 0 || slash == value.length() - 1 || value.indexOf('/') != slash) {
            throw new IllegalArgumentException("CIDR 必须包含一个前缀长度：" + raw);
        }
        String ip = value.substring(0, slash).trim();
        String prefixText = value.substring(slash + 1).trim();
        byte[] address = parseLiteral(ip);
        int maxPrefix = address.length == 4 ? MAX_PREFIX_V4 : MAX_PREFIX_V6;
        int prefix;
        try {
            prefix = Integer.parseInt(prefixText);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("CIDR 前缀长度非法：" + raw, ex);
        }
        if (prefix <= 0 || prefix > maxPrefix) {
            throw new IllegalArgumentException("CIDR 前缀长度必须在 1-" + maxPrefix + " 之间：" + raw);
        }
        return new CidrBlock(mask(address, prefix), prefix);
    }

    public boolean matches(String ip) {
        byte[] address;
        try {
            address = parseLiteral(ip);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        if (address.length != network.length) {
            return false;
        }
        int fullBytes = prefix / 8;
        for (int i = 0; i < fullBytes; i++) {
            if (address[i] != network[i]) {
                return false;
            }
        }
        int remaining = prefix % 8;
        if (remaining == 0) {
            return true;
        }
        int mask = 0xff << (8 - remaining);
        return (address[fullBytes] & mask) == (network[fullBytes] & mask);
    }

    public String canonical() {
        return canonical;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof CidrBlock block && canonical.equals(block.canonical);
    }

    @Override
    public int hashCode() {
        return canonical.hashCode();
    }

    @Override
    public String toString() {
        return canonical;
    }

    private static byte[] parseLiteral(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("IP 不能为空");
        }
        String value = raw.trim();
        if (value.startsWith("[") || value.endsWith("]") || value.indexOf('%') >= 0) {
            throw new IllegalArgumentException("只接受不带 zone id 的 IP 字面量：" + raw);
        }
        if (!isIpLiteral(value)) {
            throw new IllegalArgumentException("不是合法的 IP 字面量：" + raw);
        }
        try {
            return normalizeBytes(InetAddress.getByName(value).getAddress());
        } catch (UnknownHostException ex) {
            throw new IllegalArgumentException("不是合法的 IP 字面量：" + raw, ex);
        }
    }

    private static boolean isIpLiteral(String value) {
        if (value.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            return true;
        }
        return value.contains(":") && value.matches("[0-9a-fA-F:.]+");
    }

    private static byte[] normalizeBytes(byte[] bytes) {
        if (bytes.length == 16) {
            boolean mapped = true;
            for (int i = 0; i < 10; i++) {
                if (bytes[i] != 0) {
                    mapped = false;
                    break;
                }
            }
            if (mapped && (bytes[10] & 0xff) == 0xff && (bytes[11] & 0xff) == 0xff) {
                return Arrays.copyOfRange(bytes, 12, 16);
            }
        }
        return bytes.clone();
    }

    private static byte[] mask(byte[] address, int prefix) {
        byte[] network = address.clone();
        int fullBytes = prefix / 8;
        int remaining = prefix % 8;
        if (remaining != 0) {
            network[fullBytes] &= (byte) (0xff << (8 - remaining));
            fullBytes++;
        }
        for (int i = fullBytes; i < network.length; i++) {
            network[i] = 0;
        }
        return network;
    }

    private static String toCanonical(byte[] network) {
        if (network.length == 16) {
            return toCompressedIpv6(network);
        }
        try {
            return InetAddress.getByAddress(network).getHostAddress();
        } catch (UnknownHostException ex) {
            throw new IllegalStateException("CIDR 网络地址转换失败", ex);
        }
    }

    /** RFC 5952 压缩：最长连续零组压成 {@code ::}，长度相同取最靠前的一段。 */
    private static String toCompressedIpv6(byte[] network) {
        int[] groups = new int[8];
        for (int i = 0; i < 8; i++) {
            groups[i] = ((network[i * 2] & 0xff) << 8) | (network[i * 2 + 1] & 0xff);
        }
        int bestStart = -1;
        int bestLength = 0;
        for (int i = 0; i < groups.length; i++) {
            if (groups[i] != 0) {
                continue;
            }
            int start = i;
            while (i < groups.length && groups[i] == 0) {
                i++;
            }
            int length = i - start;
            if (length >= 2 && length > bestLength) {
                bestStart = start;
                bestLength = length;
            }
        }
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < groups.length; i++) {
            if (i == bestStart) {
                result.append("::");
                i += bestLength - 1;
                continue;
            }
            if (result.length() > 0 && result.charAt(result.length() - 1) != ':') {
                result.append(':');
            }
            result.append(Integer.toHexString(groups[i]));
        }
        return result.toString();
    }
}
