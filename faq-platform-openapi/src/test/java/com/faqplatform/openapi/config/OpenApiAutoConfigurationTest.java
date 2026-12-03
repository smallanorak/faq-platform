package com.faqplatform.openapi.config;

import com.faqplatform.openapi.support.IdempotencyStore;
import com.faqplatform.openapi.support.InMemoryIdempotencyStore;
import com.faqplatform.openapi.support.InMemoryNonceStore;
import com.faqplatform.openapi.support.NonceStore;
import com.faqplatform.openapi.support.RedisIdempotencyStore;
import com.faqplatform.openapi.support.RedisNonceStore;
import com.faqplatform.openapi.support.TenantRateLimiter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * store 取值容错：拼错/大小写不符应回退 memory 而不是启动失败；
 * 明确写 redis 但容器里没有 StringRedisTemplate 时必须失败。
 */
class OpenApiAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(OpenApiAutoConfiguration.class);

    @Test
    void defaultStoreIsMemory() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(NonceStore.class);
            assertThat(context.getBean(NonceStore.class)).isInstanceOf(InMemoryNonceStore.class);
            assertThat(context.getBean(TenantRateLimiter.class)).isNotNull();
            assertThat(context.getBean(IdempotencyStore.class)).isInstanceOf(InMemoryIdempotencyStore.class);
        });
    }

    @Test
    void spellingVariantFallsBackToMemory() {
        runner.withPropertyValues("faq.openapi.store=Redis").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(NonceStore.class)).isInstanceOf(InMemoryNonceStore.class);
            assertThat(context.getBean(TenantRateLimiter.class)).isNotNull();
        });
    }

    @Test
    void unknownValueFallsBackToMemory() {
        runner.withPropertyValues("faq.openapi.store=rediss").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(NonceStore.class)).isInstanceOf(InMemoryNonceStore.class);
        });
    }

    @Test
    void redisStoreWithoutTemplateFailsFast() {
        runner.withPropertyValues("faq.openapi.store=redis").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .rootCause()
                    .hasMessageContaining("StringRedisTemplate");
        });
    }

    @Test
    void redisStoreWithTemplateUsesRedisImpl() {
        runner.withPropertyValues("faq.openapi.store=redis")
                .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(NonceStore.class)).isInstanceOf(RedisNonceStore.class);
                    assertThat(context.getBean(IdempotencyStore.class)).isInstanceOf(RedisIdempotencyStore.class);
                });
    }
}
