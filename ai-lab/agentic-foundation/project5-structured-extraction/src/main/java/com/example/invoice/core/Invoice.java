package com.example.invoice.core;

import java.util.List;
import java.math.BigDecimal;

/**
 * Nullable extracted fields are intentional. Validation is separate from deserialization.
 */
public record Invoice(String invoiceId, String supplier, String date, String currency,
                      Category category, String otherDetail, List<Line> lines,
                      BigDecimal statedTotal, BigDecimal calculatedTotal, Boolean conflictDetected) {
    public enum Category {GOODS, SERVICES, OTHER, UNCLEAR}

    public record Line(String description, BigDecimal quantity, BigDecimal unitPrice) {
    }

    public Invoice {
        if (lines != null) lines = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(lines));
    }

    public static Invoice sample(BigDecimal reportedTotal, BigDecimal calculated, boolean conflict) {
        return new Invoice("INV-100", "Acme", "2026-11-20", "USD", Category.GOODS, null,
                List.of(new Line("Cable", new BigDecimal("2"), new BigDecimal("25.00"))), reportedTotal, calculated, conflict);
    }
}
