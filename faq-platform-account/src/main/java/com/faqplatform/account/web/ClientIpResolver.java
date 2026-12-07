package com.faqplatform.account.web;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 解析真实客户端 IP：只有请求直接来自可信代理时才读取 {@code X-Forwarded-For}。
 *
 * <p>不配置 {@code faq.console.trusted-proxies} 时永远使用 {@code remoteAddr}，避免客户端
 * 伪造 XFF 绕过登录/短信限流。配置后从右向左跳过可信代理，取第一个不可信地址；代理链
 * 左侧可能被客户端伪造，左侧地址不参与判断。</p>
 */
public final class ClientIpResolver {

    private static final String UNKNOWN = "unknown";

    private final List<Subnet> trustedProxies;

    public ClientIpResolver(String trustedProxies) {
        this.trustedProxies = parseTrustedProxies(trustedProxies);
    }

    public String resolve(HttpServletRequest request) {
        String remote = normalizeIp(request.getRemoteAddr());
        if (!isIpLiteral(remote)) {
            return UNKNOWN;
        }
        if (trustedProxies.isEmpty() || !isTrusted(remote)) {
            return remote;
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded == null || forwarded.isBlank()) {
            return remote;
        }
        String[] hops = forwarded.split(",");
        for (int i = hops.length - 1; i >= 0; i--) {
            String hop = normalizeIp(hops[i]);
            if (!isIpLiteral(hop)) {
                continue;
            }
            if (!isTrusted(hop)) {
                return hop;
            }
        }
        for (String hop : hops) {
            String candidate = normalizeIp(hop);
            if (isIpLiteral(candidate)) {
                return candidate;
            }
        }
        return remote;
    }

    private boolean isTrusted(String ip) {
        byte[] address = parseAddress(ip);
        if (address == null) {
            return false;
        }
        for (Subnet subnet : trustedProxies) {
            if (subnet.matches(address)) {
                return true;
            }
        }
        return false;
    }

    private static List<Subnet> parseTrustedProxies(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        List<Subnet> subnets = new ArrayList<>();
        for (String part : value.split(",")) {
            String cidr = part.trim();
            if (cidr.isEmpty()) {
                continue;
            }
            String[] pieces = cidr.split("/", -1);
            if (pieces.length > 2) {
                throw new IllegalArgumentException("faq.console.trusted-proxies 含非法 CIDR：" + cidr);
            }
            String ip = normalizeIp(pieces[0]);
            byte[] address = parseAddress(ip);
            if (address == null) {
                throw new IllegalArgumentException("faq.console.trusted-proxies 含非法 IP：" + cidr);
            }
            int maxPrefix = address.length * 8;
            int prefix = maxPrefix;
            if (pieces.length == 2) {
                try {
                    prefix = Integer.parseInt(pieces[1].trim());
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException("faq.console.trusted-proxies 含非法前缀长度：" + cidr, ex);
                }
            }
            if (prefix < 0 || prefix > maxPrefix) {
                throw new IllegalArgumentException("faq.console.trusted-proxies 前缀长度越界：" + cidr);
            }
            subnets.add(new Subnet(address, prefix));
        }
        return List.copyOf(subnets);
    }

    private static String normalizeIp(String value) {
        if (value == null) {
            return "";
        }
        String ip = value.trim();
        if (ip.startsWith("[") && ip.endsWith("]")) {
            ip = ip.substring(1, ip.length() - 1);
        }
        int zone = ip.indexOf('%');
        if (zone >= 0) {
            ip = ip.substring(0, zone);
        }
        return ip;
    }

    private static boolean isIpLiteral(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            return true;
        }
        return lower.contains(":") && lower.matches("[0-9a-f:.]+");
    }

    private static byte[] parseAddress(String ip) {
        if (!isIpLiteral(ip)) {
            return null;
        }
        try {
            return normalizeBytes(InetAddress.getByName(ip).getAddress());
        } catch (UnknownHostException ex) {
            return null;
        }
    }

    /** IPv4-mapped IPv6（::ffff:10.0.0.1）按 IPv4 处理，避免与 IPv4 CIDR 匹配不上。 */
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
                byte[] ipv4 = new byte[4];
                System.arraycopy(bytes, 12, ipv4, 0, 4);
                return ipv4;
            }
        }
        return bytes;
    }

    private record Subnet(byte[] network, int prefix) {

        boolean matches(byte[] address) {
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
    }
}
