package com.faqplatform.admin.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 分类维护请求。parentId 为空表示根分类。
 */
public record CategoryRequest(
        Long parentId,
        @NotBlank(message = "不能为空") @Size(max = 64, message = "长度不能超过 64") String name,
        Integer sortNo) {
}
