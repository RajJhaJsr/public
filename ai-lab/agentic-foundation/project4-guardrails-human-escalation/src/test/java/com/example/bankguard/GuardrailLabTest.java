package com.example.bankguard;

import org.junit.jupiter.api.Test;

import java.time.*;

import static org.junit.jupiter.api.Assertions.*;
import static com.example.bankguard.GuardrailLab.*;
import static com.example.bankguard.core.RefundCase.Status.*;

class GuardrailLabTest {
    private final GuardrailLab lab = new GuardrailLab(Clock.fixed(Instant.parse("2026-11-30T10:00:00Z"), ZoneOffset.UTC));

    @Test
    void coreChecks() throws Exception {
        new CoreChecks().run();
    }

    @Test
    void preHookBlocksBeforeDelegate() {
        var t = lab.fresh(25000, SUPPORT);
        assertTrue(lab.invoke(t, "process_refund", refund(25000)).contains("PREREQUISITE_REQUIRED"));
        assertEquals(0, t.requestInvocations);
    }

    @Test
    void legitimateToolRequestsApproval() {
        var t = lab.fresh(25000, SUPPORT);
        lab.verify(t);
        lab.invoke(t, "process_refund", refund(25000));
        assertEquals(WAITING_APPROVAL, t.state.status());
        assertEquals(1, t.requestInvocations);
    }

    @Test
    void aboveThresholdRedirectsWithoutDelegate() {
        var t = lab.fresh(50001, SUPPORT);
        lab.verify(t);
        lab.invoke(t, "process_refund", refund(50001));
        assertEquals(ESCALATED, t.state.status());
        assertEquals(0, t.requestInvocations);
    }

    @Test
    void malformedArgumentsFailClosed() {
        var t = lab.fresh(25000, SUPPORT);
        lab.verify(t);
        assertTrue(lab.invoke(t, "process_refund", "{\"paymentId\":\"PAY-100\",\"cents\":25.5}").contains("INVALID_ARGUMENTS"));
        assertEquals(0, t.requestInvocations);
    }

    @Test
    void postHookNormalizes() {
        var t = lab.fresh(25000, SUPPORT);
        lab.verify(t);
        var a = lab.invoke(t, "legacy_payment_status", "{\"format\":\"unix\"}");
        assertTrue(a.contains("SETTLED"));
        assertFalse(a.contains("internalDebug"));
        assertFalse(a.contains("timestamp"));
    }

    @Test
    void nativeApproval() {
        var t = lab.fresh(25000, SUPPORT);
        lab.verify(t);
        lab.invoke(t, "process_refund", refund(25000));
        lab.nativeConfirmation(t, true);
        assertEquals(COMPLETED, t.state.status());
    }

    @Test
    void nativeDenial() {
        var t = lab.fresh(25000, SUPPORT);
        lab.verify(t);
        lab.invoke(t, "process_refund", refund(25000));
        lab.nativeConfirmation(t, false);
        assertEquals(DENIED, t.state.status());
        assertTrue(t.state.receipt().isEmpty());
    }

    @Test
    void multiStepPreservesVerifiedState() {
        var t = lab.fresh(25000, SUPPORT);
        assertTrue(lab.multiStep(t).contains("WAITING_APPROVAL"));
        assertEquals(WAITING_APPROVAL, t.state.status());
    }

    @Test
    void allStagesRun() throws Exception {
        for (int i = 1; i <= 13; i++) lab.stage("4." + i);
    }
}
