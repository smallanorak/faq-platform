package com.faqplatform.admin.web;

import jakarta.validation.constraints.NotBlank;

/**
 * 状态流转请求：目标状态名（DRAFT/PENDING/PUBLISHED/OFFLINE）。
 */
public record StatusRequest(@NotBlank(message = "不能为空") String status) {
}
