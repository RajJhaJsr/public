package com.example.bankguard.core;

import java.time.Instant;
import java.util.Objects;

/**
 * All money values are integer USD cents. No model-generated authorization fields.
 */
public record RefundCase(String id, String principal, String paymentId, long requestedCents,
                         boolean verified, Status status, String approvalId, String approver,
                         Instant expiresAt, String reason, String receipt, long revision) {
    public enum Status {OPEN, WAITING_APPROVAL, APPROVED, DENIED, ESCALATED, COMPLETED}

    public RefundCase {
        Objects.requireNonNull(id);
        Objects.requireNonNull(principal);
        Objects.requireNonNull(paymentId);
        Objects.requireNonNull(status);
        Objects.requireNonNull(approvalId);
        Objects.requireNonNull(approver);
        Objects.requireNonNull(expiresAt);
        Objects.requireNonNull(reason);
        Objects.requireNonNull(receipt);
        if (!id.matches("[A-Za-z0-9_-]{1,64}") || requestedCents <= 0 || revision < 0)
            throw new IllegalArgumentException("Invalid case");
    }

    public static RefundCase open(String id, String principal, String payment, long cents) {
        return new RefundCase(id, principal, payment, cents, false, Status.OPEN, "", "", Instant.EPOCH, "", "", 0);
    }

    RefundCase next(boolean verified, Status status, String approvalId, String approver, Instant expiry, String reason, String receipt) {
        return new RefundCase(id, principal, paymentId, requestedCents, verified, status, approvalId, approver, expiry, reason, receipt, revision + 1);
    }
}
