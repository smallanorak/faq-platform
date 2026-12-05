package com.faqplatform.core.model;

import java.time.Instant;
import java.util.List;

/**
 * 标准问题文档（FAQ 召回与生成阶段的统一载体）。
 * <p>插件层只依赖本对象，不感知数据库结构，便于替换存储实现。</p>
 */
public record FaqDoc(
        Long id,
        Long tenantId,
        String question,
        String answer,
        AnswerType answerType,
        Long categoryId,
        List<String> tags,
        List<String> synonyms,
        int weight,
        Status status,
        Instant effectiveFrom,
        Instant effectiveTo) {

    public FaqDoc {
        tags = tags == null ? List.of() : List.copyOf(tags);
        synonyms = synonyms == null ? List.of() : List.copyOf(synonyms);
        answerType = answerType == null ? AnswerType.TEXT : answerType;
        status = status == null ? Status.DRAFT : status;
    }

    /** 兼容旧调用：不设有效期即长期有效。 */
    public FaqDoc(
            Long id,
            Long tenantId,
            String question,
            String answer,
            AnswerType answerType,
            Long categoryId,
            List<String> tags,
            List<String> synonyms,
            int weight,
            Status status) {
        this(id, tenantId, question, answer, answerType, categoryId, tags, synonyms, weight, status, null, null);
    }

    public FaqDoc withSynonyms(List<String> newSynonyms) {
        return new FaqDoc(
                id,
                tenantId,
                question,
                answer,
                answerType,
                categoryId,
                tags,
                newSynonyms,
                weight,
                status,
                effectiveFrom,
                effectiveTo);
    }

    public FaqDoc withStatus(Status newStatus) {
        return new FaqDoc(
                id,
                tenantId,
                question,
                answer,
                answerType,
                categoryId,
                tags,
                synonyms,
                weight,
                newStatus,
                effectiveFrom,
                effectiveTo);
    }

    /** 答案承载形态。 */
    public enum AnswerType {
        TEXT,
        MARKDOWN,
        LINK
    }

    /** FAQ 生命周期四态：草稿 -> 待审 -> 已发布 -> 已下线。 */
    public enum Status {
        DRAFT,
        PENDING,
        PUBLISHED,
        OFFLINE
    }
}
