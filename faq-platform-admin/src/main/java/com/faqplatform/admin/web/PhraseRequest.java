package com.faqplatform.admin.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 场景话术新增 / 编辑入参。
 * <p>enabled 为空按启用处理，避免前端漏传导致静默停用。</p>
 */
public record PhraseRequest(
        @NotBlank(message = "场景不能为空") @Size(max = 32) String scene,
        @Size(max = 100, message = "标题不能超过 100 字") String title,
        @NotBlank(message = "话术内容不能为空") @Size(max = 2000, message = "话术内容不能超过 2000 字") String content,
        Integer sortNo,
        Boolean enabled,
        @Size(max = 255, message = "备注不能超过 255 字") String remark) {
}
