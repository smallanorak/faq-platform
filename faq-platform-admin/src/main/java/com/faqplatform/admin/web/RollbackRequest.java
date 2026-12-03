package com.faqplatform.admin.web;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * 回滚请求：目标版本号，来自版本列表。
 */
public record RollbackRequest(@NotNull(message = "不能为空") @Min(value = 1, message = "版本号从 1 开始") Integer version) {
}
