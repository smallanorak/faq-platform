package com.faqplatform.core.spi;

/**
 * 生成前的租户 token 配额检查。
 *
 * <p>配额只约束「生成」这一步：FAQ 直出与兜底不消耗模型，也不受额度影响。未装配实现时
 * Pipeline 不限制生成，保持 Lite 形态零依赖；租户未设额度（{@code dailyTokenLimit=0}）
 * 同样不限。</p>
 */
public interface TokenQuotaGuard {

    /**
     * 查询租户当日 token 用量与额度。
     *
     * @return 配额快照；实现不可用、租户不存在或未设额度时返回 {@code null}，调用方不限制
     */
    TokenQuota quotaOf(Long tenantId);

    /**
     * @param dailyLimit 每日 token 额度，0 表示不限
     * @param usedToday  当日已用 token（prompt + completion）
     */
    record TokenQuota(long dailyLimit, long usedToday) {

        public boolean limited() {
            return dailyLimit > 0;
        }

        public boolean exhausted() {
            return limited() && usedToday >= dailyLimit;
        }

        /** 当日剩余额度；未设额度时返回 -1 表示不限。 */
        public long remaining() {
            return limited() ? Math.max(dailyLimit - usedToday, 0) : -1;
        }
    }
}
