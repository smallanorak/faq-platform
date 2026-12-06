package com.faqplatform.billing.service;

import com.faqplatform.core.tenant.QuotaGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 计费额度闸门：按「本周期已用次数 + 余额」判断还能不能生成。
 *
 * <p>口径（方案 6.9）：</p>
 * <ul>
 *   <li>TRAFFIC（PAYG）：预充值，余额大于 0 才允许生成；</li>
 *   <li>TIME：套餐内含次数未用完放行；用完后从余额扣超额费，余额为 0 则降级兜底；</li>
 *   <li>取不到套餐（存量租户/未开通计费）一律放行，保持原有行为。</li>
 * </ul>
 *
 * <p>这里只影响「生成」，FAQ 召回与命中不受影响；取数异常也放行，避免计费库故障伤到问答。</p>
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
        long balance = billing.balance(tenantId);
        if ("TRAFFIC".equals(plan.billingMode())) {
            return balance > 0;
        }
        long included = plan.includedCalls();
        if (included <= 0 || usage.usedCalls() < included) {
            return true;
        }
        // 免费档用完额度即停生成，余额再多也不放行；升级到付费套餐才继续
        if ("FREE".equals(plan.code())) {
            log.info(
                    "[tenant={}] 免费档本周期已用 {} 次（含 {}），本次拒绝生成",
                    tenantId,
                    usage.usedCalls(),
                    included);
            return false;
        }
        boolean allowed = balance > 0;
        if (!allowed) {
            log.info(
                    "[tenant={}] 套餐 {} 本周期已用 {} 次（含 {}），余额为 0，本次降级兜底",
                    tenantId,
                    plan.code(),
                    usage.usedCalls(),
                    included);
        }
        return allowed;
    }
}
