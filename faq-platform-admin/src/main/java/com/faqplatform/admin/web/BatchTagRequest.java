package com.faqplatform.admin.web;

import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * 批量打标签请求。
 *
 * @param ids  目标 FAQ 主键，去重后最多 200 条
 * @param tags 标签列表；REPLACE 模式允许空表示清空全部标签
 * @param mode ADD 追加 / REMOVE 移除 / REPLACE 覆盖，默认 ADD
 */
public record BatchTagRequest(
        @NotEmpty(message = "不能为空") List<Long> ids,
        List<String> tags,
        String mode) {
}
