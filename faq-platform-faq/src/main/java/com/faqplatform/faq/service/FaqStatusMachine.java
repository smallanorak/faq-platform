package com.faqplatform.faq.service;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * FAQ 状态机：草稿 → 待审 → 已发布 → 已下线。
 * <pre>
 * DRAFT     → PENDING, PUBLISHED（管理员直发）
 * PENDING   → PUBLISHED（审核通过）, DRAFT（驳回）
 * PUBLISHED → OFFLINE
 * OFFLINE   → PENDING（重新走审核）, PUBLISHED（管理员直接恢复）
 * </pre>
 * 非法流转一律拒绝，避免通过接口把内容推到不该出现的状态。
 * <p><b>幂等语义</b>：{@code from == to} 视为成功（重复提交不应报错），
 * 由调用方在写库前短路；这里保留校验是为了兜住直接调用状态机的场景。</p>
 */
public final class FaqStatusMachine {

    private static final Map<FaqDoc.Status, Set<FaqDoc.Status>> ALLOWED = Map.of(
            FaqDoc.Status.DRAFT, EnumSet.of(FaqDoc.Status.PENDING, FaqDoc.Status.PUBLISHED),
            FaqDoc.Status.PENDING, EnumSet.of(FaqDoc.Status.PUBLISHED, FaqDoc.Status.DRAFT),
            FaqDoc.Status.PUBLISHED, EnumSet.of(FaqDoc.Status.OFFLINE),
            FaqDoc.Status.OFFLINE, EnumSet.of(FaqDoc.Status.PENDING, FaqDoc.Status.PUBLISHED));

    private FaqStatusMachine() {
    }

    /** 当前状态是否已完成目标状态（幂等短路用）。 */
    public static boolean isSatisfied(FaqDoc.Status from, FaqDoc.Status to) {
        return from == to;
    }

    public static void check(FaqDoc.Status from, FaqDoc.Status to) {
        if (!ALLOWED.getOrDefault(from, Set.of()).contains(to)) {
            throw new BizException(ErrorCode.FAQ_STATUS_INVALID,
                    "不允许从 " + from + " 流转到 " + to);
        }
    }
}
