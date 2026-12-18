package com.example.invoice;

import java.math.BigDecimal;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * Pure extraction sinks: no payment, database mutation or other side effect.
 */
public final class ExtractionTools {
    public record Metadata(String invoiceId, String supplier, String date) {
    }

    public record CreditNote(String creditId, String originalInvoiceId, BigDecimal creditAmount) {
    }

    @Tool(name = "extract_metadata", description = "Extract invoice identifiers, supplier and normalized date; do not use for credit notes.")
    public Metadata metadata(String invoiceId, @ToolParam(required = false, description = "Supplier printed in source; null if absent") String supplier, String date) {
        return new Metadata(invoiceId, supplier, date);
    }

    @Tool(name = "extract_credit_note", description = "Extract credit note ID, referenced invoice and credit amount; use only for credit notes.")
    public CreditNote credit(String creditId, String originalInvoiceId, BigDecimal creditAmount) {
        return new CreditNote(creditId, originalInvoiceId, creditAmount);
    }
}
