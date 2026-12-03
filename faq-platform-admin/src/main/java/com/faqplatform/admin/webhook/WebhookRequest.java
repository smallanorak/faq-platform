package com.faqplatform.admin.webhook;

/**
 * WebHook 新建 / 修改请求。
 *
 * @param url     回调地址，仅 http/https；修改时为空表示不改
 * @param secret  HMAC 密钥，16-128 位；修改时为空表示不轮换
 * @param events  订阅事件，逗号分隔，`*` 表示全部，`faq.*` 前缀匹配
 * @param enabled 是否启用，可空（修改时为空保持原值）
 * @param remark  备注
 */
public record WebhookRequest(String url, String secret, String events, Boolean enabled, String remark) {
}
