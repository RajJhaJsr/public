package com.example.invoice.core;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

public final class Validation {
    private Validation() {
    }

    public enum Kind {CORRECTABLE, MISSING_SOURCE, AMBIGUOUS, CONFLICT}

    public record Issue(String field, Kind kind, String message, String detectedPattern) {
    }

    /**
     * Only facts actually known by deterministic source preprocessing. No model confidence here.
     */
    public record Evidence(boolean supplierAbsent, boolean totalAbsent, boolean ambiguous, BigDecimal printedTotal) {
    }

    public static List<Issue> check(Invoice i, Evidence e) {
        var errors = new ArrayList<Issue>();
        if (i == null) return List.of(new Issue("invoice", Kind.CORRECTABLE, "No object returned", "NULL_OBJECT"));
        if (e.ambiguous())
            errors.add(new Issue("source", Kind.AMBIGUOUS, "Contradictory or unclear source", "AMBIGUOUS_SOURCE"));
        if (e.supplierAbsent())
            errors.add(new Issue("supplier", Kind.MISSING_SOURCE, "Supplier absent from source; keep null", "MISSING_SUPPLIER"));
        else if (i.supplier() == null || i.supplier().isBlank())
            errors.add(new Issue("supplier", Kind.CORRECTABLE, "Supplier is present in source; extract it", "EMPTY_FIELD"));
        if (i.invoiceId() == null || i.invoiceId().isBlank())
            errors.add(new Issue("invoiceId", Kind.AMBIGUOUS, "Invoice ID needs verification", "MISSING_ID"));
        try {
            LocalDate.parse(i.date());
        } catch (RuntimeException ex) {
            errors.add(new Issue("date", Kind.CORRECTABLE, "Use ISO date YYYY-MM-DD", "DATE_FORMAT"));
        }
        try {
            Currency.getInstance(i.currency());
        } catch (RuntimeException ex) {
            errors.add(new Issue("currency", Kind.AMBIGUOUS, "Verify ISO currency from source", "CURRENCY"));
        }
        if (i.category() == null || i.category() == Invoice.Category.UNCLEAR)
            errors.add(new Issue("category", Kind.AMBIGUOUS, "Review unclear category", "UNCLEAR_CATEGORY"));
        if (i.category() == Invoice.Category.OTHER && (i.otherDetail() == null || i.otherDetail().isBlank()))
            errors.add(new Issue("otherDetail", Kind.CORRECTABLE, "OTHER requires detail", "OTHER_DETAIL"));
        if (e.totalAbsent())
            errors.add(new Issue("statedTotal", Kind.MISSING_SOURCE, "Printed total absent; keep null", "MISSING_TOTAL"));
        else if (i.statedTotal() == null || (e.printedTotal() != null && i.statedTotal().compareTo(e.printedTotal()) != 0))
            errors.add(new Issue("statedTotal", Kind.CORRECTABLE, "Extract the printed total exactly: " + e.printedTotal(), "WRONG_TOTAL"));
        BigDecimal actual = BigDecimal.ZERO;
        boolean valid = i.lines() != null && !i.lines().isEmpty();
        if (valid) for (var line : i.lines()) {
            if (line == null || line.quantity() == null || line.unitPrice() == null || line.quantity().signum() <= 0 || line.unitPrice().signum() < 0) {
                valid = false;
                break;
            }
            actual = actual.add(line.quantity().multiply(line.unitPrice()));
        }
        if (!valid)
            errors.add(new Issue("lines", Kind.AMBIGUOUS, "Missing or invalid line items; verify source", "INVALID_LINES"));
        else {
            if (i.calculatedTotal() == null || actual.compareTo(i.calculatedTotal()) != 0)
                errors.add(new Issue("calculatedTotal", Kind.CORRECTABLE, "Sum quantity * unitPrice = " + actual, "ARITHMETIC"));
            boolean conflict = i.statedTotal() != null && actual.compareTo(i.statedTotal()) != 0;
            if (i.conflictDetected() == null || i.conflictDetected() != conflict)
                errors.add(new Issue("conflictDetected", Kind.CORRECTABLE, "Conflict flag must be " + conflict, "CONFLICT_FLAG"));
            if (conflict && e.printedTotal() != null && actual.compareTo(e.printedTotal()) != 0 && i.statedTotal().compareTo(e.printedTotal()) == 0)
                errors.add(new Issue("statedTotal", Kind.CONFLICT, "Printed total disagrees with line items; preserve both", "SOURCE_CONFLICT"));
        }
        return List.copyOf(errors);
    }
}
