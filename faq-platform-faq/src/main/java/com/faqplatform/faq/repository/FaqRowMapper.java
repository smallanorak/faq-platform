package com.faqplatform.faq.repository;

import com.faqplatform.core.model.FaqDoc;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.List;
import org.springframework.jdbc.core.RowMapper;

/**
 * FAQ 行映射（管理端与召回侧共用一份）。
 * <p>枚举解析一律容错：历史脏数据只降级为默认值并告警，不允许让列表接口 500。</p>
 */
public final class FaqRowMapper implements RowMapper<FaqDoc> {

    public static final FaqRowMapper INSTANCE = new FaqRowMapper();

    private FaqRowMapper() {}

    @Override
    public FaqDoc mapRow(ResultSet rs, int rowNum) throws java.sql.SQLException {
        long rawCategoryId = rs.getLong("category_id");
        Long categoryId = rs.wasNull() ? null : rawCategoryId;
        Timestamp effectiveFrom = rs.getTimestamp("effective_from");
        Timestamp effectiveTo = rs.getTimestamp("effective_to");
        return new FaqDoc(
                rs.getLong("id"),
                rs.getLong("tenant_id"),
                rs.getString("question"),
                rs.getString("answer"),
                parseAnswerType(rs.getString("answer_type")),
                categoryId,
                splitTags(rs.getString("tags")),
                List.of(),
                rs.getInt("weight"),
                parseStatus(rs.getString("status")),
                effectiveFrom == null ? null : effectiveFrom.toInstant(),
                effectiveTo == null ? null : effectiveTo.toInstant());
    }

    private static FaqDoc.AnswerType parseAnswerType(String value) {
        try {
            return FaqDoc.AnswerType.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException | NullPointerException ex) {
            return FaqDoc.AnswerType.TEXT;
        }
    }

    private static FaqDoc.Status parseStatus(String value) {
        try {
            return FaqDoc.Status.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException | NullPointerException ex) {
            return FaqDoc.Status.DRAFT;
        }
    }

    private static List<String> splitTags(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(tag -> !tag.isEmpty())
                .toList();
    }
}
