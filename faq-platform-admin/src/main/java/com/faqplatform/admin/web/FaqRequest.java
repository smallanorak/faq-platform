package com.faqplatform.admin.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/**
 * 管理端 FAQ 维护请求体。
 */
public record FaqRequest(
        @NotBlank(message = "不能为空") @Size(max = 500, message = "长度不能超过 500") String question,
        @NotBlank(message = "不能为空") String answer,
        String answerType,
        Long categoryId,
        List<String> tags,
        List<String> synonyms,
        Integer weight,
        Boolean publish,
        Instant effectiveFrom,
        Instant effectiveTo) {}
