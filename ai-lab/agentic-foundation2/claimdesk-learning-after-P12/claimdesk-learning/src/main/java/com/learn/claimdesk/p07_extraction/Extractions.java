package com.learn.claimdesk.p07_extraction;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.ai.tool.annotation.ToolParam;

/**
 * The target shapes of P7, as records. Each record IS a JSON schema: Spring AI generates the schema from
 * it (for .entity() and for tool input schemas), and Jackson turns the model's JSON back into it.
 *
 * <p>Schema design rules shown here (compare {@link NaiveInvoice} with {@link Invoice}):
 * <ul>
 * <li>A field the document may not contain is optional ({@code required = false}) and documented as
 * "null if not printed". A required field pushes the model to invent a value.</li>
 * <li>Enums get OTHER + a free-text detail field, and UNCLEAR for genuinely ambiguous cases.</li>
 * <li>Format rules (ISO dates, decimal amounts, ISO currency codes) are spelled out in descriptions.</li>
 * <li>The model also reports its own sum and a conflict flag, so code can compare, and a confidence per field.</li>
 * </ul>
 */
public final class Extractions {

    private Extractions() {
    }

    public enum WorkCategory { PLUMBING, BODYWORK, GLAZING, ROOFING, FENCING_AND_GARDEN, OTHER, UNCLEAR }

    public enum Fault { POLICYHOLDER, THIRD_PARTY, SHARED, UNCLEAR, OTHER }

    public enum DocumentType { REPAIR_INVOICE, POLICE_REPORT, CLAIM_FORM, PHOTOS, OTHER }

    public record LineItem(
            @ToolParam(description = "What was supplied or done, as printed") String description,
            @ToolParam(required = false, description = "Net amount WITHOUT VAT, decimal, e.g. 120.00; null if not printed")
            BigDecimal amount) {
    }

    /** A repair invoice, designed for extraction. */
    public record Invoice(
            @ToolParam(description = "Business that issued the invoice") String supplier,
            @ToolParam(required = false, description = "Invoice number exactly as printed; null if none is printed")
            String invoiceNumber,
            @ToolParam(required = false, description = "Invoice date as ISO YYYY-MM-DD; null if none is printed")
            LocalDate invoiceDate,
            @ToolParam(description = "Kind of work. OTHER if none fits (then fill categoryDetail); UNCLEAR if the "
                    + "document does not say") WorkCategory category,
            @ToolParam(required = false, description = "Required when category is OTHER or UNCLEAR: the work in a few words")
            String categoryDetail,
            @ToolParam(description = "ISO 4217 currency code, e.g. GBP for £") String currency,
            @ToolParam(description = "Every priced line, net of VAT. VAT is never a line item") List<LineItem> lineItems,
            @ToolParam(required = false, description = "VAT amount; null if no VAT is charged") BigDecimal vat,
            @ToolParam(required = false, description = "Total as printed on the invoice; null if no total is printed")
            BigDecimal statedTotal,
            @ToolParam(required = false, description = "Your own sum of the line items plus VAT") BigDecimal calculatedTotal,
            @ToolParam(description = "true if calculatedTotal differs from statedTotal") boolean conflictDetected,
            @ToolParam(required = false, description = "Your confidence 0.0-1.0 per field name, e.g. {\"invoiceDate\":0.6}")
            Map<String, Double> confidence) {
    }

    /** The first-draft schema: every field required, free-text category, no room for "not printed". */
    public record NaiveInvoice(String supplier, String invoiceNumber, LocalDate invoiceDate, String category,
            List<LineItem> lineItems, BigDecimal total, String currency) {
    }

    public record PoliceReport(
            @ToolParam(description = "Police reference as printed") String reference,
            @ToolParam(required = false, description = "ISO YYYY-MM-DD; null if not printed") LocalDate incidentDate,
            @ToolParam(required = false, description = "Where it happened; null if not printed") String location,
            @ToolParam(description = "Who the report says caused it. UNCLEAR when the accounts conflict and the "
                    + "report does not decide") Fault fault,
            @ToolParam(required = false, description = "Required for OTHER or UNCLEAR: why, in one sentence")
            String faultDetail) {
    }

    /** Always extracted first (forced tool choice), so routing never depends on the model's mood. */
    public record DocumentMetadata(
            @ToolParam(description = "Kind of document") DocumentType documentType,
            @ToolParam(required = false, description = "Who issued it; null if unknown") String issuer,
            @ToolParam(required = false, description = "ISO YYYY-MM-DD; null if not printed") LocalDate documentDate) {
    }
}
