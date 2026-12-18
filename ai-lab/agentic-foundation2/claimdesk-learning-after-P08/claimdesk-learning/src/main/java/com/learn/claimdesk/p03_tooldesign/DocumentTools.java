package com.learn.claimdesk.p03_tooldesign;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import com.learn.claimdesk.core.Domain.ClaimDocument;
import com.learn.claimdesk.core.Domain.DocumentText;
import com.learn.claimdesk.core.FaultInjector;
import com.learn.claimdesk.core.Fixtures;

/**
 * Focused, constrained document tools: the result of splitting one generic analyze_document.
 * Every tool takes the claim being handled plus a document id, never a URL or a path, and
 * returns a {@link ToolResult}: short data with a next-step hint, or a structured error.
 */
public class DocumentTools {

    public record InvoiceTotals(String documentId, String currency, BigDecimal lineItemsSum, BigDecimal statedTotal,
            boolean itemsAddUp, int lineItems) {}
    public record Summary(String documentId, String type, String title, String extract) {}
    public record Verification(String documentId, String verdict, List<String> checked, List<String> evidence) {}
    public record DocumentView(String documentId, String type, String title, String text, boolean truncated) {}

    /** Size cap: a tool result is read by the model on every later call, so it must stay small. */
    public static final int TEXT_CAP = 300;
    private static final Pattern CLAIM_ID = Pattern.compile("CLM-\\d{4}");
    private static final Pattern DOC_ID = Pattern.compile("DOC-\\d{4}");
    private static final Pattern AMOUNT_AT_END = Pattern.compile("(\\d[\\d,]*\\.\\d{2})\\s*$");
    private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*(\\.\\d+)?");

    private final Map<String, ClaimDocument> documents;
    private final Map<String, String> texts;
    private final FaultInjector faults;

    public DocumentTools(FaultInjector faults) {
        this.documents = Fixtures.claimDocuments().stream().collect(Collectors.toMap(ClaimDocument::documentId, d -> d));
        this.texts = Fixtures.documentTexts().stream().collect(Collectors.toMap(DocumentText::documentId, DocumentText::text));
        this.faults = faults;
    }

    @Tool(name = "find_claim_documents", description = """
            List the documents of ONE type received for a claim: id, title, date received. \
            Types: CLAIM_FORM, PHOTOS, REPAIR_INVOICE, POLICE_REPORT, ADJUSTER_NOTE. \
            Example: {"claimId": "CLM-1002", "type": "POLICE_REPORT"}. An empty list means none was received. \
            Returns titles only: to read a document use load_claim_document.""")
    public ToolResult findClaimDocuments(@ToolParam(description = "Claim id, e.g. CLM-1002") String claimId,
            @ToolParam(description = "Document type, e.g. POLICE_REPORT") String type) {
        System.out.println("  [app runs tool] find_claim_documents(" + claimId + ", " + type + ")");
        ToolResult invalid = checkClaimId(claimId);
        if (invalid != null) {
            return invalid;
        }
        try {
            faults.check("find_claim_documents"); // where the call to the document store would be
        }
        catch (FaultInjector.FaultException e) {
            // "Couldn't search" is NOT "found nothing": never turn a failure into an empty list.
            return ToolResult.transientError("Document store unavailable: " + e.getMessage());
        }
        List<ClaimDocument> found = documents.values().stream()
                .filter(d -> d.claimId().equals(claimId) && d.type().equalsIgnoreCase(type))
                .sorted((a, b) -> a.documentId().compareTo(b.documentId())).toList();
        return ToolResult.ok(found, found.isEmpty()
                ? "No " + type + " received for " + claimId + ". This is a valid answer, not an error."
                : "To read one, call load_claim_document with its documentId.");
    }

    @Tool(name = "load_claim_document", description = """
            Read the text of one document attached to the claim you are handling. \
            Example: {"claimId": "CLM-1001", "documentId": "DOC-5003"}. Only document ids (DOC- and four digits) \
            of THIS claim are accepted; it cannot open URLs, files or other claims' documents. \
            Text is capped at 300 characters: for invoice amounts use extract_invoice_totals.""")
    public ToolResult loadClaimDocument(@ToolParam(description = "Claim id, e.g. CLM-1001") String claimId,
            @ToolParam(description = "Document id, e.g. DOC-5003") String documentId) {
        return withDocument("load_claim_document", claimId, documentId, doc -> {
            String text = texts.get(doc.documentId());
            boolean truncated = text.length() > TEXT_CAP;
            return ToolResult.ok(new DocumentView(doc.documentId(), doc.type(), doc.title(),
                    truncated ? text.substring(0, TEXT_CAP) : text, truncated), null);
        });
    }

    @Tool(name = "extract_invoice_totals", description = """
            For a REPAIR_INVOICE only: add up the line items and read the stated total. Returns currency, \
            lineItemsSum, statedTotal and itemsAddUp. Example: {"claimId": "CLM-1001", "documentId": "DOC-5003"}. \
            Use it for questions about invoice amounts or totals. Do not use it for other document types.""")
    public ToolResult extractInvoiceTotals(@ToolParam(description = "Claim id, e.g. CLM-1001") String claimId,
            @ToolParam(description = "Document id of a repair invoice, e.g. DOC-5003") String documentId) {
        return withDocument("extract_invoice_totals", claimId, documentId, doc -> {
            if (!doc.type().equals("REPAIR_INVOICE")) {
                return ToolResult.validation(documentId + " is a " + doc.type()
                        + ", not a REPAIR_INVOICE. Use summarize_document for other document types.");
            }
            BigDecimal sum = BigDecimal.ZERO;
            BigDecimal stated = null;
            int items = 0;
            for (String line : texts.get(documentId).split("\n")) {
                Matcher amount = AMOUNT_AT_END.matcher(line);
                if (!amount.find()) {
                    continue;
                }
                BigDecimal value = new BigDecimal(amount.group(1).replace(",", ""));
                if (line.toLowerCase().contains("total")) {
                    stated = value;
                } else {
                    sum = sum.add(value);
                    items++;
                }
            }
            InvoiceTotals totals = new InvoiceTotals(documentId, "GBP", sum, stated,
                    stated != null && stated.compareTo(sum) == 0, items);
            return ToolResult.ok(totals, totals.itemsAddUp() ? null : "Totals differ: flag this to an adjuster.");
        });
    }

    @Tool(name = "summarize_document", description = """
            A short extract of any claim document (claim form, adjuster note, police report, photos): its type, \
            title and opening lines (max 160 characters). \
            Example: {"claimId": "CLM-1001", "documentId": "DOC-5004"}. Use it to say what a document is about. \
            Not for amounts or totals: use extract_invoice_totals.""")
    public ToolResult summarizeDocument(@ToolParam(description = "Claim id, e.g. CLM-1001") String claimId,
            @ToolParam(description = "Document id, e.g. DOC-5004") String documentId) {
        return withDocument("summarize_document", claimId, documentId, doc -> {
            String flat = texts.get(documentId).replace("\n", " / ");
            return ToolResult.ok(new Summary(documentId, doc.type(), doc.title(),
                    flat.length() <= 160 ? flat : flat.substring(0, 157) + "..."), null);
        });
    }

    @Tool(name = "verify_statement_against_document", description = """
            Check whether the numbers in a statement (amounts, dates) appear in one claim document. \
            Returns verdict SUPPORTED, NOT_SUPPORTED or NOTHING_TO_CHECK, plus the matching lines. \
            Example: {"claimId": "CLM-1001", "documentId": "DOC-5003", "statement": "The plumber charged 534.60"}. \
            It checks numbers only, not opinions or wording.""")
    public ToolResult verifyStatementAgainstDocument(@ToolParam(description = "Claim id, e.g. CLM-1001") String claimId,
            @ToolParam(description = "Document id, e.g. DOC-5003") String documentId,
            @ToolParam(description = "The statement to check, e.g. The total was 534.60") String statement) {
        return withDocument("verify_statement_against_document", claimId, documentId, doc -> {
            String text = texts.get(documentId);
            List<String> checked = new ArrayList<>();
            List<String> evidence = new ArrayList<>();
            boolean allFound = true;
            // Ids like CLM-1001 are references, not claims about the document, so they are skipped.
            Matcher number = NUMBER.matcher(statement.replaceAll("(CLM|DOC)-\\d{4}", ""));
            while (number.find()) {
                String value = number.group().replace(",", "");
                checked.add(value);
                List<String> lines = text.lines().filter(l -> l.replace(",", "").contains(value)).toList();
                allFound &= !lines.isEmpty();
                evidence.addAll(lines);
            }
            String verdict = checked.isEmpty() ? "NOTHING_TO_CHECK" : allFound ? "SUPPORTED" : "NOT_SUPPORTED";
            return ToolResult.ok(new Verification(documentId, verdict, checked, evidence), null);
        });
    }

    /** The checks every document tool shares; runs {@code action} only on a document of this claim. */
    private ToolResult withDocument(String tool, String claimId, String documentId,
            Function<ClaimDocument, ToolResult> action) {
        System.out.println("  [app runs tool] " + tool + "(" + claimId + ", " + documentId + ")");
        ToolResult invalid = checkClaimId(claimId);
        if (invalid != null) {
            return invalid;
        }
        if (documentId == null || !DOC_ID.matcher(documentId).matches()) {
            return ToolResult.validation("documentId must be DOC- followed by four digits, e.g. DOC-5003. You sent '"
                    + documentId + "'. This tool opens claim documents by id only; it cannot fetch URLs or files.");
        }
        ClaimDocument doc = documents.get(documentId);
        if (doc == null) {
            return ToolResult.validation("No document " + documentId + ". Use find_claim_documents to list ids.");
        }
        if (!doc.claimId().equals(claimId)) {
            // Least privilege: say it is not allowed, but do not reveal whose claim it belongs to.
            return ToolResult.permission(documentId + " is not attached to " + claimId
                    + ". Only documents of the claim being handled can be opened.");
        }
        return action.apply(doc);
    }

    private static ToolResult checkClaimId(String claimId) {
        if (claimId != null && CLAIM_ID.matcher(claimId).matches()) {
            return null;
        }
        String digits = claimId == null ? "" : claimId.replaceAll("\\D", "");
        String hint = digits.length() == 4 ? " Did you mean 'CLM-" + digits + "'?" : "";
        return ToolResult.validation("claimId must be CLM- followed by four digits, e.g. CLM-1001. You sent '"
                + claimId + "'." + hint);
    }

    /** Used by stage 2's generic tool, which has no claim scope. */
    String rawText(String documentId) {
        return texts.get(documentId);
    }
}
