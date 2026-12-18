package com.learn.claimdesk.p07_extraction;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.learn.claimdesk.p07_extraction.Extractions.Invoice;
import com.learn.claimdesk.p07_extraction.Extractions.LineItem;
import com.learn.claimdesk.p07_extraction.Extractions.WorkCategory;

/**
 * Checks MEANING, which a schema cannot: a schema guarantees "statedTotal is a number", not "the lines add up".
 * Each issue says whether a retry can fix it:
 * <ul>
 * <li>FIXABLE: the information is in the document but was read or placed wrongly (arithmetic, wrong field,
 * format). A retry with the exact error usually fixes it.</li>
 * <li>MISSING: the document does not contain it (the model said null). No retry can produce it; a person
 * must get a better document.</li>
 * </ul>
 */
public class ExtractionValidator {

    public enum Kind { FIXABLE, MISSING }

    public record Issue(String field, Kind kind, String message) {
        @Override
        public String toString() {
            return kind + " " + field + ": " + message;
        }
    }

    private static final BigDecimal TOLERANCE = new BigDecimal("0.01"); // rounding on printed invoices

    private final LocalDate today;
    private final double minConfidence;

    public ExtractionValidator(LocalDate today, double minConfidence) {
        this.today = today;
        this.minConfidence = minConfidence;
    }

    public List<Issue> validate(Invoice invoice) {
        List<Issue> issues = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO;
        boolean allPriced = true;
        for (LineItem item : invoice.lineItems()) {
            if (item.amount() == null) {
                allPriced = false;
                issues.add(new Issue("lineItems", Kind.MISSING, "no price printed for '" + item.description() + "'"));
            }
            else {
                sum = sum.add(item.amount());
            }
            if (item.description() != null && item.description().toUpperCase(java.util.Locale.ROOT).contains("VAT")) {
                issues.add(new Issue("lineItems", Kind.FIXABLE, "VAT is listed as a line item; it belongs in 'vat'"));
            }
        }
        BigDecimal vat = invoice.vat() == null ? BigDecimal.ZERO : invoice.vat();
        BigDecimal ourTotal = sum.add(vat);

        if (invoice.statedTotal() == null) {
            issues.add(new Issue("statedTotal", Kind.MISSING, "no total is printed on the document"));
        }
        else if (allPriced && ourTotal.subtract(invoice.statedTotal()).abs().compareTo(TOLERANCE) > 0) {
            // We compute the sum ourselves; the model's calculatedTotal and conflictDetected are hints, not proof.
            issues.add(new Issue("lineItems", Kind.FIXABLE, "line items " + sum + " + VAT " + vat + " = " + ourTotal
                    + ", but the printed total is " + invoice.statedTotal()
                    + ". Re-read each line: a value may be in the wrong field."));
        }
        if (invoice.invoiceDate() != null && invoice.invoiceDate().isAfter(today)) {
            issues.add(new Issue("invoiceDate", Kind.FIXABLE, invoice.invoiceDate() + " is in the future"));
        }
        if (invoice.currency() == null || !invoice.currency().matches("[A-Z]{3}")) {
            issues.add(new Issue("currency", Kind.FIXABLE, "'" + invoice.currency() + "' is not an ISO 4217 code"));
        }
        if ((invoice.category() == WorkCategory.OTHER || invoice.category() == WorkCategory.UNCLEAR)
                && (invoice.categoryDetail() == null || invoice.categoryDetail().isBlank())) {
            issues.add(new Issue("categoryDetail", Kind.FIXABLE, "required when category is " + invoice.category()));
        }
        return issues;
    }

    /** Fields the model itself was unsure about: they go to a person even when every check passes. */
    public List<String> lowConfidenceFields(Invoice invoice) {
        List<String> fields = new ArrayList<>();
        Map<String, Double> confidence = invoice.confidence() == null ? Map.of() : invoice.confidence();
        confidence.forEach((field, score) -> {
            if (score < minConfidence) {
                fields.add(field + "=" + score);
            }
        });
        return fields;
    }
}
