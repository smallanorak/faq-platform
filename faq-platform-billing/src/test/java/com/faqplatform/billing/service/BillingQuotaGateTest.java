package com.faqplatform.billing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 额度闸门的判定口径：TRAFFIC 看余额，TIME 看含额与超额余额，无套餐放行。 */
class BillingQuotaGateTest {

    private static final long TENANT = 42L;

    private BillingService billing;
    private BillingQuotaGate gate;

    @BeforeEach
    void setUp() {
        billing = mock(BillingService.class);
        gate = new BillingQuotaGate(billing);
        when(billing.accountStatus(TENANT)).thenReturn("ENABLED");
    }

    @Test
    void deniesWhenAccountSuspended() {
        when(billing.cycleUsage(TENANT)).thenReturn(usage(plan("PAYG", "TRAFFIC", 0), 10));
        when(billing.accountStatus(TENANT)).thenReturn("SUSPENDED");

        assertThat(gate.allowGeneration(TENANT)).isFalse();
    }

    @Test
    void allowsWhenTenantHasNoPlan() {
        when(billing.cycleUsage(TENANT)).thenReturn(usage(null, 10));

        assertThat(gate.allowGeneration(TENANT)).isTrue();
    }

    @Test
    void deniesTrafficWhenBalanceIsZero() {
        when(billing.cycleUsage(TENANT)).thenReturn(usage(plan("PAYG", "TRAFFIC", 0), 10));
        when(billing.balance(TENANT)).thenReturn(0L);

        assertThat(gate.allowGeneration(TENANT)).isFalse();
    }

    @Test
    void allowsTrafficWhenBalancePositive() {
        when(billing.cycleUsage(TENANT)).thenReturn(usage(plan("PAYG", "TRAFFIC", 0), 10));
        when(billing.availableCent(TENANT)).thenReturn(150L);

        assertThat(gate.allowGeneration(TENANT)).isTrue();
    }

    @Test
    void allowsTimeWithinIncludedCallsEvenWithZeroBalance() {
        when(billing.cycleUsage(TENANT)).thenReturn(usage(plan("BASIC", "TIME", 20_000), 19_999));
        when(billing.balance(TENANT)).thenReturn(0L);

        assertThat(gate.allowGeneration(TENANT)).isTrue();
    }

    @Test
    void deniesTimeOverageWithoutBalance() {
        when(billing.cycleUsage(TENANT)).thenReturn(usage(plan("BASIC", "TIME", 20_000), 20_000));
        when(billing.balance(TENANT)).thenReturn(0L);

        assertThat(gate.allowGeneration(TENANT)).isFalse();
    }

    @Test
    void allowsTimeOverageWhenBalanceCanCover() {
        when(billing.cycleUsage(TENANT)).thenReturn(usage(plan("BASIC", "TIME", 20_000), 25_000));
        when(billing.availableCent(TENANT)).thenReturn(9900L);

        assertThat(gate.allowGeneration(TENANT)).isTrue();
    }

    @Test
    void deniesFreePlanOverageEvenWithBalance() {
        when(billing.cycleUsage(TENANT)).thenReturn(usage(plan("FREE", "TIME", 100), 100));
        when(billing.availableCent(TENANT)).thenReturn(9900L);

        assertThat(gate.allowGeneration(TENANT)).isFalse();
    }

    @Test
    void allowsFreePlanWithinIncludedCalls() {
        when(billing.cycleUsage(TENANT)).thenReturn(usage(plan("FREE", "TIME", 100), 99));

        assertThat(gate.allowGeneration(TENANT)).isTrue();
    }

    @Test
    void deniesFreePlanWhenTokensExceededEvenCallsRemain() {
        when(billing.cycleUsage(TENANT)).thenReturn(usage(plan("FREE", "TIME", 100, 200_000), 50, 200_000));
        when(billing.availableCent(TENANT)).thenReturn(9900L);

        assertThat(gate.allowGeneration(TENANT)).isFalse();
    }

    @Test
    void allowsFreePlanWhenBothCallsAndTokensRemain() {
        when(billing.cycleUsage(TENANT)).thenReturn(usage(plan("FREE", "TIME", 100, 200_000), 50, 100_000));

        assertThat(gate.allowGeneration(TENANT)).isTrue();
    }

    @Test
    void allowsNullTenant() {
        assertThat(gate.allowGeneration(null)).isTrue();
    }

    private static BillingService.CycleUsage usage(BillingService.PlanView plan, long usedCalls) {
        return usage(plan, usedCalls, 0L);
    }

    private static BillingService.CycleUsage usage(BillingService.PlanView plan, long usedCalls, long usedTokens) {
        return new BillingService.CycleUsage(
                plan, usedCalls, usedTokens, usedTokens, 0L, 0L, "BASIC", Instant.now(), Instant.now());
    }

    private static BillingService.PlanView plan(String code, String mode, long includedCalls) {
        return plan(code, mode, includedCalls, 0L);
    }

    private static BillingService.PlanView plan(String code, String mode, long includedCalls, long includedTokens) {
        return new BillingService.PlanView(
                code, code, mode, 0L, "MONTH", includedCalls, includedTokens, 0L, 0L, 10, 500, false, 0, false, 200);
    }
}
