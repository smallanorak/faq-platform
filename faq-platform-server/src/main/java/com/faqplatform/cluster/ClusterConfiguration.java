package com.faqplatform.cluster;

import com.faqplatform.core.spi.SearchIndexInvalidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * 多实例协同装配：仅当 {@code faq.cluster.enabled=true} 且引入了 Redis 时生效。
 * <p>单实例 / Lite 演示不需要打开；打开后索引失效通过 Redis Pub/Sub 在实例间广播。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "faq.cluster", name = "enabled", havingValue = "true")
@ConditionalOnClass(StringRedisTemplate.class)
public class ClusterConfiguration {

    private static final Logger log = LoggerFactory.getLogger(ClusterConfiguration.class);

    @Bean
    public RedisIndexBroadcaster redisIndexBroadcaster(StringRedisTemplate redisTemplate,
                                                       ObjectProvider<SearchIndexInvalidator> invalidators) {
        RedisIndexBroadcaster broadcaster = new RedisIndexBroadcaster(redisTemplate, invalidators);
        log.info("集群模式已开启，实例标识={}，索引变更将通过 {} 广播",
                broadcaster.instanceId(), RedisIndexBroadcaster.CHANNEL);
        return broadcaster;
    }

    @Bean
    public RedisMessageListenerContainer faqIndexListenerContainer(RedisConnectionFactory connectionFactory,
                                                                   RedisIndexBroadcaster broadcaster) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(broadcaster, new ChannelTopic(RedisIndexBroadcaster.CHANNEL));
        return container;
    }
}
