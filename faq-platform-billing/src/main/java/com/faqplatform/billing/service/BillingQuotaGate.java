package com.faqplatform.billing.service;

import com.faqplatform.core.tenant.QuotaGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 计费额度闸门：按「套餐内含 + 可用额度」判断还能不能生成。
 *
 * <p>可用额度 = 余额 + 授信 - 实时未出账 - 预授权，见 {@link BillingService#availableCent(long)}。</p>
 *
 * <ul>
 *   <li>TRAFFIC（PAYG）：可用额度大于 0 才允许生成；</li>
 *   <li>TIME：套餐内含次数/token 未用完放行；任一超额后必须有可用额度兜底，不再无条件放行 token 超额；</li>
 *   <li>FREE：调用次数或 token 任一套餐额度用完即停，余额再多也不放行；</li>
 *   <li>租户配置了单周期消费上限且已触顶时，拒绝生成；</li>
 *   <li>计费账户被运营暂停时，拒绝生成；</li>
 *   <li>取不到套餐（存量租户/未开通计费）一律放行，保持原有行为。</li>
 * </ul>
 *
 * <p>这里只影响「生成」，FAQ 召回与命中不受影响；取数异常由 BillingService 回退，避免计费库故障伤到问答。</p>
 */
public class BillingQuotaGate implements QuotaGate {

    private static final Logger log = LoggerFactory.getLogger(BillingQuotaGate.class);

    private final BillingService billing;

    public BillingQuotaGate(BillingService billing) {
        this.billing = billing;
    }

    @Override
    public boolean allowGeneration(Long tenantId) {
        if (tenantId == null) {
            return true;
        }
        BillingService.CycleUsage usage = billing.cycleUsage(tenantId);
        BillingService.PlanView plan = usage.plan();
        if (plan == null) {
            return true;
        }
        if (!"ENABLED".equals(billing.accountStatus(tenantId))) {
            log.info("[tenant={}] 计费账户已暂停，本次拒绝生成", tenantId);
            return false;
        }
        if (billing.hasUnpaidBill(tenantId)) {
            log.info("[tenant={}] 存在未结清账单，本次拒绝生成，支付后自动恢复", tenantId);
            return false;
        }
        if (billing.spendCapExceeded(tenantId)) {
            log.info("[tenant={}] 本周期实时消费已触及账户上限，本次拒绝生成", tenantId);
            return false;
        }
        long available = billing.availableCent(tenantId);
        if ("TRAFFIC".equals(plan.billingMode())) {
            return available > 0;
        }
        long included = plan.includedCalls();
        boolean callsExceeded = included > 0 && usage.usedCalls() >= included;
        long includedTokens = plan.includedTokens();
        boolean tokensExceeded = includedTokens > 0 && usage.usedTokens() >= includedTokens;
        if (!callsExceeded && !tokensExceeded) {
            return true;
        }
        // 免费档是硬上限：调用次数或 token 任一触顶即停生成，余额再多也不放行；升级到付费套餐才继续
        if ("FREE".equals(plan.code())) {
            log.info(
                    "[tenant={}] 免费档本周期已用 {} 次 / {} token（含 {} 次 / {} token），本次拒绝生成",
                    tenantId,
                    usage.usedCalls(),
                    usage.usedTokens(),
                    included,
                    includedTokens);
            return false;
        }
        // 付费 TIME 的超额（次数或 token）统一由可用额度兜底；额度不足则降级兜底
        boolean allowed = available > 0;
        if (!allowed) {
            log.info(
                    "[tenant={}] 套餐 {} 本周期已用 {} 次 / {} token（含 {} 次 / {} token），可用额度 {} 分，本次降级兜底",
                    tenantId,
                    plan.code(),
                    usage.usedCalls(),
                    usage.usedTokens(),
                    included,
                    includedTokens,
                    available);
        }
        return allowed;
    }
}
