package com.example.bankguard.core;

import java.time.*;
import java.util.*;

import static com.example.bankguard.core.RefundCase.Status.*;

/**
 * Deterministic domain boundary. The model may request actions; only this service changes state.
 */
public final class RefundPolicy {
    public enum Role {SUPPORT_AGENT, READ_ONLY, APPROVER}

    public record Actor(String id, Role role) {
        public Actor {
            Objects.requireNonNull(id);
            Objects.requireNonNull(role);
        }
    }

    public record Payment(String id, String owner, long refundableCents, boolean disputed, String rootCause) {
    }

    public record Result(String code, String message, RefundCase state) {
        public boolean changedFrom(RefundCase before) {
            return state.revision() != before.revision();
        }
    }

    public static final long LIMIT_CENTS = 50_000;
    private final Clock clock;
    private final Map<String, Payment> payments;

    public RefundPolicy(Clock clock) {
        this(clock, Map.of(
                "PAY-100", new Payment("PAY-100", "CUS-100", 80_000, false, "Duplicate debit"),
                "PAY-200", new Payment("PAY-200", "CUS-200", 70_000, false, "Cancelled order"),
                "PAY-300", new Payment("PAY-300", "CUS-100", 60_000, true, "Open dispute")));
    }

    public RefundPolicy(Clock clock, Map<String, Payment> payments) {
        this.clock = clock;
        this.payments = Map.copyOf(payments);
    }

    private Result result(String code, String text, RefundCase s) {
        return new Result(code, text, s);
    }

    private boolean support(Actor a) {
        return a.role() == Role.SUPPORT_AGENT;
    }

    private boolean owns(RefundCase s, Payment p) {
        return p != null && p.owner().equals(s.principal());
    }

    public Result verify(RefundCase s, Actor a, String customerId) {
        if (!support(a))
            return result("FORBIDDEN", "Support role required", s);
        if (s.status() != OPEN)
            return result("INVALID_STATE", "Case not open", s);
        if (!s.principal().equals(customerId) || !owns(s, payments.get(s.paymentId())))
            return result("IDENTITY_MISMATCH", "Customer or payment not authorized", s);
        if (s.verified()) return result("VERIFIED", "Already verified", s);
        return result("VERIFIED", "Trusted principal and payment ownership matched", s.next(true, OPEN, "", "", Instant.EPOCH, "", ""));
    }

    /**
     * Pre-tool gate. Used at both callback and domain boundary. No model-supplied role or verification boolean.
     */
    public Result preflight(RefundCase s, Actor a, String paymentId, long cents) {
        if (!support(a))
            return result("FORBIDDEN", "Support role required", s);
        if (!s.verified())
            return result("PREREQUISITE_REQUIRED", "Verify customer first", s);
        if (!s.paymentId().equals(paymentId) || s.requestedCents() != cents || cents <= 0)
            return result("REQUEST_MISMATCH", "Refund must match trusted case", s);
        Payment p = payments.get(paymentId);
        if (!owns(s, p))
            return result("FORBIDDEN", "Payment ownership failed", s);
        if (cents > LIMIT_CENTS)
            return result("LIMIT_EXCEEDED", "Refund above $500 requires manual handling", s);
        if (p.disputed()) return result("POLICY_EXCEPTION", "Open dispute requires human review", s);
        if (cents > p.refundableCents())
            return result("INSUFFICIENT_REFUNDABLE", "Amount exceeds refundable balance", s);
        return result("ALLOWED", "Policy checks passed", s);
    }

    public Result request(RefundCase s, Actor a, String paymentId, long cents) {
        if (s.status() != OPEN)
            return result("INVALID_STATE", "Case already resolved or pending", s);
        Result gate = preflight(s, a, paymentId, cents);
        if (Set.of("LIMIT_EXCEEDED", "POLICY_EXCEPTION").contains(gate.code()))
            return escalate(s, gate.code());
        if (!gate.code().equals("ALLOWED"))
            return gate;
        return result("WAITING_APPROVAL", "No refund executed", s.next(true, WAITING_APPROVAL, UUID.randomUUID().toString(), "", clock.instant().plus(Duration.ofMinutes(30)), "", ""));
    }

    /**
     * Only the host calls this; not registered as an LLM tool.
     */
    public Result decide(RefundCase s, Actor a, String approvalId, boolean allow) {
        if (a.role() != Role.APPROVER || a.id().equals(s.principal()))
            return result("FORBIDDEN", "Independent approver required", s);
        if (s.status() != WAITING_APPROVAL || !s.approvalId().equals(approvalId))
            return result("STALE_DECISION", "No matching pending approval", s);
        if (!clock.instant().isBefore(s.expiresAt())) return escalate(s, "APPROVAL_EXPIRED");
        return result(allow ? "APPROVED" : "DENIED", allow ? "Approval recorded" : "Human denied refund",
                s.next(true, allow ? APPROVED : DENIED, s.approvalId(), a.id(), s.expiresAt(), allow ? "" : "HUMAN_DENIED", ""));
    }

    /**
     * Fake ledger and workflow status are one snapshot; a production payment service needs its own idempotency key.
     */
    public Result execute(RefundCase s, Actor a, String paymentId, long cents) {
        if (!support(a)) return result("FORBIDDEN", "Support role required", s);
        if (!s.paymentId().equals(paymentId) || s.requestedCents() != cents)
            return result("REQUEST_MISMATCH", "Approved request differs", s);
        if (s.status() == COMPLETED) return result("ALREADY_COMPLETED", s.receipt(), s);
        Result gate = preflight(s, a, paymentId, cents);
        if (!gate.code().equals("ALLOWED")) return gate;
        if (s.status() != APPROVED || s.approver().isBlank() || s.approvalId().isBlank())
            return result("APPROVAL_REQUIRED", "No approved refund", s);
        if (!clock.instant().isBefore(s.expiresAt())) return escalate(s, "APPROVAL_EXPIRED");
        String receipt = "REF-" + s.approvalId();
        return result("COMPLETED", receipt, s.next(true, COMPLETED, s.approvalId(), s.approver(), s.expiresAt(), "", receipt));
    }

    public Result escalate(RefundCase s, String reason) {
        if (s.status() == COMPLETED || s.status() == DENIED || s.status() == ESCALATED)
            return result("INVALID_STATE", "Terminal case", s);
        return result("ESCALATED", "Human support required: " + reason, s.next(s.verified(), ESCALATED, s.approvalId(), s.approver(), s.expiresAt(), reason, ""));
    }

    public Map<String, Object> handoff(RefundCase s) {
        Payment p = payments.get(s.paymentId());
        // Do not disclose payment facts for an unverified customer.
        return Map.of("caseId", s.id(), "customerId", s.principal(), "paymentId", s.verified() ? s.paymentId() : "UNVERIFIED",
                "currency", "USD", "requestedCents", s.requestedCents(), "rootCause", s.verified() && owns(s, p) ? p.rootCause() : "Not verified",
                "reason", s.reason(), "status", s.status().name(), "recommendedAction", "Review identity, policy and refund eligibility; do not auto-execute.");
    }
}
