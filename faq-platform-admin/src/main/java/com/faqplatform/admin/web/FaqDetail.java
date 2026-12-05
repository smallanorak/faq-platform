package com.faqplatform.admin.web;

import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.faq.service.FaqService;
import java.time.Instant;
import java.util.List;

/**
 * FAQ 详情视图：{@link FaqDoc} 的全部内容字段 + 最近一次提交/发布留痕。
 * <p>字段与 {@code FaqDoc} 一一对应且同名，JSON 形状对前端完全不变——只是多了四个尾巴字段。
 * 不把留痕塞进 {@code FaqDoc}，是因为那是 core 里给插件层用的召回载体，
 * 插件不需要知道谁点的发布按钮。</p>
 *
 * @param submittedBy 最近一次提交审核的人（管理令牌 name）
 * @param submittedAt 提交时间，从未提交过为 null
 * @param publishedBy 最近一次发布的人
 * @param publishedAt 发布时间，从未发布过为 null
 */
public record FaqDetail(
        Long id,
        Long tenantId,
        String question,
        String answer,
        FaqDoc.AnswerType answerType,
        Long categoryId,
        List<String> tags,
        List<String> synonyms,
        int weight,
        FaqDoc.Status status,
        String submittedBy,
        Instant submittedAt,
        String publishedBy,
        Instant publishedAt) {

    static FaqDetail of(FaqDoc doc, FaqService.StatusActors actors) {
        return new FaqDetail(
                doc.id(),
                doc.tenantId(),
                doc.question(),
                doc.answer(),
                doc.answerType(),
                doc.categoryId(),
                doc.tags(),
                doc.synonyms(),
                doc.weight(),
                doc.status(),
                actors == null ? null : actors.submittedBy(),
                actors == null ? null : actors.submittedAt(),
                actors == null ? null : actors.publishedBy(),
                actors == null ? null : actors.publishedAt());
    }
}
