package com.faqplatform.core.config;

import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.pipeline.AnswerPipeline;
import com.faqplatform.core.pipeline.PipelineProperties;
import com.faqplatform.core.pipeline.PluginRegistry;
import com.faqplatform.core.spi.FallbackPhraseResolver;
import com.faqplatform.core.spi.FaqPlugin;
import com.faqplatform.core.spi.SessionTurnStore;
import com.faqplatform.core.spi.SystemPromptStore;
import com.faqplatform.core.spi.TokenQuotaGuard;
import com.faqplatform.core.tenant.GenerationGate;
import com.faqplatform.core.web.GlobalExceptionHandler;
import com.faqplatform.core.web.TraceIdFilter;
import jakarta.servlet.Filter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;

/**
 * 内核自动装配：插件注册表、编排器、全局异常处理。
 * <p>插件缺失不阻断启动，Pipeline 自动降级。</p>
 */
@AutoConfiguration
@EnableConfigurationProperties(PipelineProperties.class)
public class FaqCoreAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(FaqCoreAutoConfiguration.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * 敏感字段主密钥：租户模型 Key、WebHook 与支付渠道密钥共用。
     *
     * <p>显式配置优先；本地未配置时使用用户目录下的密钥文件（首次自动生成并复用），
     * 避免「门户保存模型 Key 直接报主密钥缺失」。生产 profile 的启动门禁仍要求显式
     * {@code faq.openapi.secret-key}，不会落到这个本地文件。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public SecretCipher secretCipher(
            @Value("${faq.openapi.secret-key:}") String secretKey,
            @Value("${faq.openapi.secret-key-previous:}") String previousKey,
            @Value("${faq.openapi.dev-key-file:}") String devKeyFile) {
        SecretCipher current = SecretCipher.fromHex(secretKey).orElse(null);
        if (current == null) {
            current = localDevCipher(devKeyFile);
        }
        if (current == null) {
            return null;
        }
        return SecretCipher.fromHex(previousKey).map(current::withPrevious).orElse(current);
    }

    /**
     * 本地开发密钥：没有显式主密钥时，从固定文件读取；不存在则生成 32 字节并写入。
     *
     * <p>同一台机器重启后仍能解开已保存的模型 Key；多实例部署必须显式配置主密钥，
     * 否则各实例的文件不同，密文无法互通。</p>
     */
    private SecretCipher localDevCipher(String configuredPath) {
        Path path = configuredPath == null || configuredPath.isBlank()
                ? Paths.get(System.getProperty("user.home", "."), ".faq-platform", "dev-secret.key")
                : Paths.get(configuredPath);
        try {
            String hex;
            if (Files.exists(path)) {
                hex = Files.readString(path).trim();
            } else {
                hex = HexFormat.of().formatHex(randomBytes());
                Files.createDirectories(path.getParent());
                try {
                    Files.writeString(path, hex, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                } catch (java.nio.file.FileAlreadyExistsException ex) {
                    hex = Files.readString(path).trim();
                }
                restrictPermissions(path);
                log.warn("未配置 faq.openapi.secret-key，已生成本地开发主密钥 {}；生产环境必须显式配置", path);
            }
            return SecretCipher.fromHex(hex).orElse(null);
        } catch (RuntimeException | java.io.IOException ex) {
            log.warn("本地开发主密钥文件 {} 不可用，需要显式配置 faq.openapi.secret-key：{}", path, ex.getMessage());
            return null;
        }
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static void restrictPermissions(Path path) {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | java.io.IOException ignored) {
            // Windows 或不支持 POSIX 的文件系统：保留默认权限，不阻断本地启动。
        }
    }

    @Bean
    @ConditionalOnMissingBean
    public PluginRegistry pluginRegistry(List<FaqPlugin> plugins) {
        return new PluginRegistry(plugins);
    }

    @Bean
    @ConditionalOnMissingBean
    public AnswerPipeline answerPipeline(
            PluginRegistry pluginRegistry,
            PipelineProperties properties,
            ObjectProvider<FallbackPhraseResolver> fallbackPhraseResolver,
            ObjectProvider<SessionTurnStore> sessionTurnStore,
            ObjectProvider<SystemPromptStore> systemPromptStore,
            ObjectProvider<TokenQuotaGuard> tokenQuotaGuard,
            ObjectProvider<GenerationGate> generationGate) {
        // 没有业务模块提供实现时 getIfAvailable 返回 null：编排器回落全局兜底话术，按单轮处理
        return new AnswerPipeline(
                pluginRegistry,
                properties,
                fallbackPhraseResolver.getIfAvailable(),
                sessionTurnStore.getIfAvailable(),
                systemPromptStore.getIfAvailable(),
                tokenQuotaGuard.getIfAvailable(),
                generationGate.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestControllerAdvice")
    public GlobalExceptionHandler globalExceptionHandler() {
        return new GlobalExceptionHandler();
    }

    /**
     * 链路标识过滤器：order -100，排在租户（0）与各鉴权/签名过滤器之前。
     * 只负责 MDC 与响应头，不参与任何身份判定。
     */
    @Bean
    @ConditionalOnMissingBean(name = "traceIdFilter")
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<Filter> traceIdFilter() {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(new TraceIdFilter());
        registration.addUrlPatterns("/*");
        registration.setName("traceIdFilter");
        registration.setOrder(-100);
        return registration;
    }
}
