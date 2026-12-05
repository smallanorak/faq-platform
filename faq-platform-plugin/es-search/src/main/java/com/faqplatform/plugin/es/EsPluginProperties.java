package com.faqplatform.plugin.es;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Elasticsearch 召回插件配置。
 *
 * @param enabled        是否装配。默认关闭：没有 ES 的部署不该因为多引一个模块就启动失败
 * @param uri            节点地址，形如 {@code http://127.0.0.1:9200}；单节点足够，集群请配负载均衡入口
 * @param indexPrefix    索引名前缀，实际索引为 {@code 前缀-t租户ID}，租户隔离靠索引名而非字段过滤
 * @param username       Basic 认证用户名，为空则不发送 Authorization 头
 * @param password       Basic 认证密码
 * @param timeoutMs      单次请求超时。超过这个时间宁可降级到内存插件，也不让问答线程一直挂着
 * @param minScore       归一化分数下限，低于该值的候选丢弃
 * @param bootstrapBatch 索引为空时全量导入的批大小，单批过大容易被 ES 的 http.max_content_length 拒绝
 */
@ConfigurationProperties(prefix = "faq.plugin.es")
public record EsPluginProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("http://127.0.0.1:9200") String uri,
        @DefaultValue("faq") String indexPrefix,
        String username,
        String password,
        @DefaultValue("2000") int timeoutMs,
        @DefaultValue("0.2") double minScore,
        @DefaultValue("500") int bootstrapBatch) {
}
