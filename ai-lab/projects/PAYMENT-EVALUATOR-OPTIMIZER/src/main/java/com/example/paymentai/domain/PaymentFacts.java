package com.example.paymentai.domain;

import java.math.BigDecimal;
import java.time.Instant;

/** Authoritative, versioned data snapshot; never inferred from natural-language claims. */
public record PaymentFacts(String id, String ownerId, BigDecimal amount, String currency,
                           String status, boolean settled, Instant estimatedArrival,
                           String reviewReason, long version) {
    public PaymentFacts withReviewReason(String reason) {
        return new PaymentFacts(id, ownerId, amount, currency, status, settled, estimatedArrival, reason, version);
    }
}
