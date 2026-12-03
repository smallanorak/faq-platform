package com.faqplatform.admin.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * 批量状态流转请求。
 *
 * @param ids    目标 FAQ 主键，去重后最多 200 条
 * @param status 目标状态 DRAFT/PENDING/PUBLISHED/OFFLINE，非法值 400
 */
public record BatchStatusRequest(
        @NotEmpty(message = "不能为空") List<Long> ids,
        @NotBlank(message = "不能为空") String status) {
}
