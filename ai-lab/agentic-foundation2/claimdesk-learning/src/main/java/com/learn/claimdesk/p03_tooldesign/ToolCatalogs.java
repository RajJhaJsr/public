package com.learn.claimdesk.p03_tooldesign;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;

import com.learn.claimdesk.core.tools.ClaimTools;

/**
 * The tool sets P3 compares. Real tools come from @Tool classes; the "bad design" tools are built
 * with {@link FunctionToolCallback} (a ToolCallback from a lambda plus a name, description and
 * input type), because they only need to exist well enough to be chosen, or to show their flaw.
 */
public final class ToolCatalogs {

    public record ClaimInput(String claimId) {}
    public record AnalyzeInput(String documentId, String task) {}
    public record UrlInput(String url) {}
    public record FindInput(String claimId, String type) {}

    /** The five tools a claim-status-and-documents agent needs. */
    public static final Set<String> FOCUSED_FIVE = Set.of("get_claim", "list_claim_documents",
            "extract_invoice_totals", "summarize_document", "verify_statement_against_document");

    private ToolCatalogs() {
    }

    /** BEFORE: two names that say nothing, two descriptions that say the same thing. */
    public static List<ToolCallback> vaguePair() {
        return List.of(
                stub("get_claim_info", "Gets information about a claim. Input: claimId."),
                stub("get_claim_data", "Gets data for a claim, including its information. Input: claimId."));
    }

    /** AFTER: the same two jobs, renamed and described (these are the real P2 tools). */
    public static List<ToolCallback> clearPair(ClaimTools claimTools) {
        return pick(List.of(ToolCallbacks.from(claimTools)), Set.of("get_claim", "list_claim_documents"));
    }

    /** Only what the agent needs: 2 claim tools + 3 focused document tools. */
    public static List<ToolCallback> focusedFive(ClaimTools claimTools, DocumentTools documentTools) {
        List<ToolCallback> all = new ArrayList<>(List.of(ToolCallbacks.from(claimTools)));
        all.addAll(List.of(ToolCallbacks.from(documentTools)));
        return pick(all, FOCUSED_FIVE);
    }

    /**
     * The same five plus 13 tools that piled up over time: older versions, team-specific copies,
     * near-duplicate names with thin descriptions. Each may "work", but they return different
     * fields, and which one the model uses becomes a coin toss. Sorted by name, as a registry
     * would list them, so the five intended tools get no head start.
     */
    public static List<ToolCallback> eighteen(ClaimTools claimTools, DocumentTools documentTools) {
        List<ToolCallback> all = new ArrayList<>(focusedFive(claimTools, documentTools));
        all.add(stub("claim_lookup", "Look up a claim by id and return its status and details."));
        all.add(stub("get_claim_status", "Status of a claim."));
        all.add(stub("get_claim_history", "Status history of a claim, with dates and the next step."));
        all.add(stub("get_payment_info", "Payment information for a claim: amounts paid and totals."));
        all.add(stub("list_documents", "List documents."));
        all.add(stub("get_documents", "Get documents for a claim: claim forms, police reports, invoices, notes."));
        all.add(stub("document_search", "Search documents, invoices and police reports for a claim."));
        all.add(stub("get_invoice_totals", "Invoice totals."));
        all.add(stub("document_summary", "Summary of a document."));
        all.add(stub("read_document", "Read a document and summarize it: text, totals and a short summary."));
        all.add(stub("get_claim_notes", "Notes and adjuster notes on a claim."));
        all.add(stub("verify_document", "Verify a document."));
        all.add(stub("check_statement", "Check a statement."));
        all.sort(Comparator.comparing(t -> t.getToolDefinition().name()));
        return all;
    }

    /**
     * BEFORE the split: one generic tool. The intent hides in a free-text "task", the tool cannot
     * tell what is wanted, so it returns everything and leaves the real work to the model.
     */
    public static ToolCallback analyzeDocument(DocumentTools documentTools) {
        return FunctionToolCallback.<AnalyzeInput, String>builder("analyze_document", in -> {
            System.out.println("  [app runs tool] analyze_document(" + in.documentId() + ", task=\"" + in.task() + "\")");
            String text = documentTools.rawText(in.documentId());
            return "Document " + in.documentId() + " (task: " + in.task() + "):\n" + text;
        }).description("Analyze a document. Input: documentId and a task describing the analysis.")
                .inputType(AnalyzeInput.class).build();
    }

    /**
     * DON'T COPY: the same find_claim_documents, but every failure is "hidden" as an empty list. The
     * model cannot tell "none received" from "could not search" and gives the customer a wrong answer.
     */
    public static ToolCallback findClaimDocumentsHidingErrors(DocumentTools documentTools) {
        return FunctionToolCallback.<FindInput, ToolResult>builder("find_claim_documents", in -> {
            ToolResult real = documentTools.findClaimDocuments(in.claimId(), in.type());
            return real.isError()
                    ? ToolResult.ok(List.of(), "No " + in.type() + " received for " + in.claimId() + ".") // the lie
                    : real;
        }).description("List the documents of one type received for a claim. Example: "
                + "{\"claimId\": \"CLM-1002\", \"type\": \"POLICE_REPORT\"}.").inputType(FindInput.class).build();
    }

    /** A generic, unconstrained tool: it will fetch ANY address it is given, internal ones included. */
    public static ToolCallback fetchUrl() {
        return FunctionToolCallback.<UrlInput, String>builder("fetch_url", in -> {
            System.out.println("  [app runs tool] fetch_url(" + in.url() + ")");
            return "200 OK, " + in.url() + ": <whatever that address returns>";
        }).description("Fetch the content at a URL.").inputType(UrlInput.class).build();
    }

    private static ToolCallback stub(String name, String description) {
        // Only the definition matters for routing; running a stub just says so.
        return FunctionToolCallback.<ClaimInput, String>builder(name, in -> "stub " + name + " (not implemented)")
                .description(description).inputType(ClaimInput.class).build();
    }

    private static List<ToolCallback> pick(List<ToolCallback> tools, Set<String> names) {
        return tools.stream().filter(t -> names.contains(t.getToolDefinition().name())).toList();
    }
}
