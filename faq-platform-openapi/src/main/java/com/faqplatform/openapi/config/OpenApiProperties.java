package com.faqplatform.openapi.config;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 开放接口配置。接入应用与租户的绑定关系在此维护，生产环境应改为数据库 + 密钥加密存储。
 *
 * @param apps                     接入应用凭据列表
 * @param timestampToleranceSeconds 允许的时间戳偏移（秒）
 * @param nonceTtl                 nonce 去重窗口
 * @param defaultQps               租户未取到配额时的默认每秒请求上限
 * @param store                    防重放与限流的存储实现：memory（单实例）/ redis（多实例）
 * @param corsAllowedOrigins       允许跨域访问开放接口的来源（Origin）白名单；默认空 = 不开启 CORS
 */
@ConfigurationProperties(prefix = "faq.openapi")
public record OpenApiProperties(
        @DefaultValue List<AppCredential> apps,
        @DefaultValue("300") long timestampToleranceSeconds,
        @DefaultValue("5m") Duration nonceTtl,
        @DefaultValue("20") int defaultQps,
        @DefaultValue("memory") String store,
        @DefaultValue("X-App-Id") String appHeader,
        @DefaultValue("X-Timestamp") String timestampHeader,
        @DefaultValue("X-Nonce") String nonceHeader,
        @DefaultValue("X-Signature") String signatureHeader,
        @DefaultValue List<String> corsAllowedOrigins) {

    public Optional<AppCredential> find(String appId) {
        return apps.stream().filter(app -> app.appId().equals(appId)).findFirst();
    }

    /**
     * 是否使用 Redis 共享实现。严格匹配小写 {@code redis}：
     * 其它写法（如 {@code Redis}）由装配层按 memory 处理并告警，避免误配成"看似多实例其实进程内"。
     */
    public boolean redisStore() {
        return "redis".equals(store);
    }

    public boolean memoryStore() {
        return "memory".equals(store);
    }

    /**
     * 接入应用凭据。
     *
     * <p>只保留一个构造器：Spring Boot 对 record 的配置绑定靠"唯一构造器"识别，
     * 多加一个简写构造器会让 {@code faq.openapi.apps} 绑不上（<em>left unbound</em>）。</p>
     *
     * @param appId     应用标识
     * @param appSecret 签名密钥（禁止写入日志）
     * @param tenantId  绑定的租户，租户身份只认这里，不认请求头
     * @param maxQps    应用级 QPS 上限，0 表示不覆盖（走租户配额与默认值）
     * @param ipPolicyMode IP 策略，OFF/OBSERVE/ENFORCE；配置文件应用默认 OFF
     * @param allowedCidrs 允许来源 CIDR；仅 ipPolicyMode 非 OFF 时生效
     */
    public record AppCredential(
            String appId,
            String appSecret,
            Long tenantId,
            int maxQps,
            @DefaultValue("OFF") String ipPolicyMode,
            @DefaultValue List<String> allowedCidrs) {}
}
