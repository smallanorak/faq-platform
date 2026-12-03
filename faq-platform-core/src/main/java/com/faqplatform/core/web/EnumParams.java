package com.faqplatform.core.web;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * 查询参数里的枚举解析：空值放行（表示不过滤），非法值返回 400 而不是静默当成"查不到"。
 */
public final class EnumParams {

    private EnumParams() {
    }

    /**
     * @param type  枚举类型
     * @param raw   原始参数，大小写不敏感，允许首尾空白
     * @param field 参数名，用于错误文案
     * @return 解析结果；{@code raw} 为空时返回 null
     * @throws BizException 取值不在枚举内（{@link ErrorCode#PARAM_INVALID}）
     */
    public static <E extends Enum<E>> E parse(Class<E> type, String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 仅支持 " + names(type));
        }
    }

    private static <E extends Enum<E>> String names(Class<E> type) {
        return Arrays.stream(type.getEnumConstants()).map(Enum::name).collect(Collectors.joining("/"));
    }
}
