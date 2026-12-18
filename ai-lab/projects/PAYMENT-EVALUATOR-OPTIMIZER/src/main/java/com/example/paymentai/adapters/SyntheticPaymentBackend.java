package com.example.paymentai.adapters;

import com.example.paymentai.domain.PaymentFacts;
import com.example.paymentai.domain.Models.Evidence;
import com.example.paymentai.domain.Ports.EvidenceProvider;
import java.math.BigDecimal;
import java.util.*;

/** Synthetic financial data, never connected to a real banking system. */
public final class SyntheticPaymentBackend implements EvidenceProvider {
    private final Map<String, PaymentFacts> payments = Map.of(
        "PAY-1001", new PaymentFacts("PAY-1001", "cust-a", new BigDecimal("12000.00"), "USD", "PENDING_REVIEW", false, null, "Beneficiary verification is required", 1),
        "PAY-1002", new PaymentFacts("PAY-1002", "cust-a", new BigDecimal("4500.00"), "USD", "PENDING_REVIEW", false, null, "Beneficiary name mismatch in beneficiary screening review", 2),
        "PAY-1003", new PaymentFacts("PAY-1003", "cust-a", new BigDecimal("9900.00"), "USD", "PENDING_REVIEW", false, null, "CONFLICT: status discrepancy with secondary payment processor", 3),
        "PAY-1004", new PaymentFacts("PAY-1004", "cust-a", new BigDecimal("300.00"), "USD", "SETTLED", true, java.time.Instant.parse("2026-10-20T12:00:00Z"), null, 4)
    );
    @Override public Evidence initial(String paymentId, String principalId) {
        PaymentFacts p = payments.get(paymentId);
        if (p == null || !p.ownerId().equals(principalId))
            throw new SecurityException("Payment not found or not authorized");
        PaymentFacts summary = p.withReviewReason(null);
        return new Evidence(summary, List.of("payment-api:" + paymentId + ":v" + p.version()), false);
    }
    @Override public Evidence fetchDetails(Evidence previous, String principalId) {
        PaymentFacts current = payments.get(previous.payment().id());
        if (current == null || !current.ownerId().equals(principalId))
            throw new SecurityException("Payment not found or not authorized");
        if (current.version() != previous.payment().version())
            throw new IllegalStateException("Source snapshot changed; re-fetch evidence");
        List<String> ids = new ArrayList<>(previous.evidenceIds());
        ids.add("exception-api:" + current.id() + ":v" + current.version());
        return new Evidence(current, List.copyOf(ids), true);
    }
}
