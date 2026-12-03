package com.faqplatform.core.web;

import java.util.List;

/**
 * 分页返回结构。所有列表接口统一使用，禁止把裸 List 直接返回。
 */
public record PageResult<T>(long total, int page, int size, List<T> records) {

    public PageResult {
        records = records == null ? List.of() : List.copyOf(records);
    }

    public static <T> PageResult<T> of(long total, int page, int size, List<T> records) {
        return new PageResult<>(total, page, size, records);
    }
}
