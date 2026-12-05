package com.faqplatform.core.model;

/**
 * 一轮历史对话，用于多轮问答的指代消解与上下文续写。
 *
 * <p>只保留「问」与「答」的文本，不保留召回明细：历史的作用是让模型知道上一句在说什么，
 * 不是让它复述上次的检索结果。</p>
 *
 * @param question 用户当轮问题（已归一化）
 * @param answer   当轮返回给用户的答案
 */
public record LlmTurn(String question, String answer) {
}
