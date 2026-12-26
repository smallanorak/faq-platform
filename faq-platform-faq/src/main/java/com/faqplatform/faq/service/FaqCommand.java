package com.faqplatform.faq.service;

import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.text.HtmlSanitizer;
import java.time.Instant;
import java.util.List;

/**
 * FAQ 维护命令。
 *
 * @param question      标准问题
 * @param answer        答案内容
 * @param answerType    答案形态，默认纯文本
 * @param categoryId    分类
 * @param tags          标签
 * @param synonyms      同义问法
 * @param weight        权重 0–100，影响排序加成；越界按边界收敛
 * @param publish       true 直接发布，false 存草稿
 * @param effectiveFrom 生效时间，空表示立即生效
 * @param effectiveTo   失效时间，空表示长期有效
 */
public record FaqCommand(
        String question,
        String answer,
        FaqDoc.AnswerType answerType,
        Long categoryId,
        List<String> tags,
        List<String> synonyms,
        Integer weight,
        Boolean publish,
        Instant effectiveFrom,
        Instant effectiveTo) {

    public FaqCommand {
        answerType = answerType == null ? FaqDoc.AnswerType.TEXT : answerType;
        // 答案会原样回显给调用方与前台页面，入库前先清掉 <script> 之类可执行内容
        question = HtmlSanitizer.clean(question);
        answer = HtmlSanitizer.clean(answer);
        tags = tags == null ? List.of() : List.copyOf(tags);
        synonyms = synonyms == null ? List.of() : List.copyOf(synonyms);
        weight = weight == null ? 0 : Math.min(100, Math.max(0, weight));
        publish = publish != null && publish;
    }

    /** 兼容旧调用：不设置有效期。 */
    public FaqCommand(
            String question,
            String answer,
            FaqDoc.AnswerType answerType,
            Long categoryId,
            List<String> tags,
            List<String> synonyms,
            Integer weight,
            Boolean publish) {
        this(question, answer, answerType, categoryId, tags, synonyms, weight, publish, null, null);
    }
}
