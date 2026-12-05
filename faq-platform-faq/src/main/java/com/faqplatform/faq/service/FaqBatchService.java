package com.faqplatform.faq.service;

import com.faqplatform.core.audit.AuditAction;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;

/**
 * FAQ 批量操作：批量状态流转与批量打标签。
 *
 * <p>独立成 bean，不在 {@link FaqService} 内循环调用：同一次批量里，每条 FAQ
 * 必须走各自的事务与代理，一条失败不能回滚已经成功的那些，也不能丢掉它自己的审计与索引失效事件。
 * 从 {@code FaqService} 内部 self-invocation 调 {@code transition} 会让 {@code @Transactional} 失效，
 * 所以这里通过注入的 {@code FaqService} 代理逐条调用。</p>
 *
 * <p>结果语义是「部分成功」：返回成功数、失败明细，由调用方决定怎么提示。
 * 全部失败与全部成功都不抛异常，避免前端拿到 500 却不知道哪几条已生效。</p>
 */
public class FaqBatchService {

    private static final Logger log = LoggerFactory.getLogger(FaqBatchService.class);

    /** 单次批量上限，防止一个请求把租户全部条目刷一遍。 */
    public static final int MAX_BATCH = 200;

    private final FaqService faqService;
    private final ApplicationEventPublisher eventPublisher;

    public FaqBatchService(FaqService faqService, ApplicationEventPublisher eventPublisher) {
        this.faqService = faqService;
        this.eventPublisher = eventPublisher;
    }

    /**
     * 批量状态流转。每条走同一个状态机，非法流转记为失败而不是整体报错。
     *
     * @param target 目标状态，语义同单条流转
     */
    public BatchResult changeStatus(Long tenantId, List<Long> ids, FaqDoc.Status target, String operator) {
        List<Long> targets = normalizeIds(ids);
        List<ItemError> errors = new ArrayList<>();
        int ok = 0;
        for (Long id : targets) {
            try {
                faqService.transition(tenantId, id, target, operator);
                ok++;
            } catch (BizException ex) {
                errors.add(new ItemError(id, ex.getMessage()));
            } catch (RuntimeException ex) {
                log.warn("[tenant={}][faq={}] 批量状态流转失败", tenantId, id, ex);
                errors.add(new ItemError(id, "内部错误：" + ex.getClass().getSimpleName()));
            }
        }
        audit(
                tenantId,
                AuditAction.FAQ_BATCH_STATUS,
                "target=" + target + ",requested=" + targets.size() + ",ok=" + ok + ",failed=" + errors.size(),
                operator);
        return new BatchResult(targets.size(), ok, errors);
    }

    /**
     * 批量打标签。
     *
     * @param mode ADD 追加（已有的跳过）、REMOVE 移除、REPLACE 覆盖
     */
    public BatchResult tag(Long tenantId, List<Long> ids, List<String> tags, TagMode mode, String operator) {
        List<Long> targets = normalizeIds(ids);
        List<String> diff = FaqService.normalizeTags(tags);
        if (mode != TagMode.REPLACE && diff.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "ADD/REMOVE 模式下 tags 不能为空");
        }
        List<ItemError> errors = new ArrayList<>();
        int ok = 0;
        for (Long id : targets) {
            try {
                List<String> current = faqService.require(tenantId, id).tags();
                List<String> merged = merge(current, diff, mode);
                // 内容没变化时不写库、不记审计，避免「批量打标签」把 200 条都刷一遍
                if (!merged.equals(current)) {
                    faqService.updateTags(tenantId, id, merged, operator);
                }
                ok++;
            } catch (BizException ex) {
                errors.add(new ItemError(id, ex.getMessage()));
            } catch (RuntimeException ex) {
                log.warn("[tenant={}][faq={}] 批量打标签失败", tenantId, id, ex);
                errors.add(new ItemError(id, "内部错误：" + ex.getClass().getSimpleName()));
            }
        }
        audit(
                tenantId,
                AuditAction.FAQ_BATCH_TAG,
                "mode=" + mode + ",tags=" + String.join(",", diff) + ",requested=" + targets.size() + ",ok=" + ok
                        + ",failed=" + errors.size(),
                operator);
        return new BatchResult(targets.size(), ok, errors);
    }

    private List<String> merge(List<String> current, List<String> diff, TagMode mode) {
        if (mode == TagMode.REPLACE) {
            return FaqService.normalizeTags(diff);
        }
        LinkedHashSet<String> merged = new LinkedHashSet<>(current);
        if (mode == TagMode.ADD) {
            merged.addAll(diff);
        } else {
            merged.removeAll(diff);
        }
        return FaqService.normalizeTags(List.copyOf(merged));
    }

    /** 去重保序 + 空值剔除 + 上限校验。 */
    private List<Long> normalizeIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "ids 不能为空");
        }
        LinkedHashSet<Long> unique = new LinkedHashSet<>();
        for (Long id : ids) {
            if (id != null) {
                unique.add(id);
            }
        }
        if (unique.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "ids 不能为空");
        }
        if (unique.size() > MAX_BATCH) {
            throw new BizException(ErrorCode.PARAM_INVALID, "单次批量最多 " + MAX_BATCH + " 条");
        }
        return List.copyOf(unique);
    }

    private void audit(Long tenantId, AuditAction action, String detail, String operator) {
        eventPublisher.publishEvent(
                new FaqAuditEvent(tenantId, action.name(), "faq:batch", detail, operator == null ? "admin" : operator));
    }

    /** 打标签模式。 */
    public enum TagMode {
        /** 追加，已存在的标签不重复加 */
        ADD,
        /** 移除指定标签 */
        REMOVE,
        /** 整体覆盖 */
        REPLACE
    }

    /**
     * @param total     实际处理条数（ids 去重后）
     * @param succeeded 成功条数
     * @param failed    失败明细；为空表示全部成功
     */
    public record BatchResult(int total, int succeeded, List<ItemError> failed) {}

    /**
     * @param id      FAQ 主键
     * @param message 失败原因（可直接展示给运营）
     */
    public record ItemError(Long id, String message) {}
}
