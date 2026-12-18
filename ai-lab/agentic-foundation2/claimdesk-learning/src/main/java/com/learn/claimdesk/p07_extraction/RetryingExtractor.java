package com.learn.claimdesk.p07_extraction;

import java.util.ArrayList;
import java.util.List;

import com.learn.claimdesk.core.Domain.DocumentText;
import com.learn.claimdesk.core.ToolChoice;
import com.learn.claimdesk.p07_extraction.ExtractionService.Extraction;
import com.learn.claimdesk.p07_extraction.ExtractionValidator.Issue;
import com.learn.claimdesk.p07_extraction.ExtractionValidator.Kind;
import com.learn.claimdesk.p07_extraction.Extractions.Invoice;

/**
 * Extract -> validate -> retry with the exact errors, until valid or no retry can help:
 * <ul>
 * <li>only MISSING issues: stop at once. The data is not in the document, so a retry would only invite a guess.</li>
 * <li>the same issues twice in a row: stop. The retry made no progress.</li>
 * <li>{@link #MAX_ATTEMPTS} reached: stop.</li>
 * </ul>
 * A valid extraction with low-confidence fields is routed to a person instead of auto-accepted.
 */
public class RetryingExtractor {

    public enum Status { ACCEPTED, NEEDS_REVIEW, MISSING_DATA, GAVE_UP }

    public record Outcome(Status status, Invoice invoice, int attempts, List<Issue> issues, List<String> lowConfidence) {
    }

    public static final int MAX_ATTEMPTS = 3;

    private final ExtractionService service;
    private final ExtractionValidator validator;

    public RetryingExtractor(ExtractionService service, ExtractionValidator validator) {
        this.service = service;
        this.validator = validator;
    }

    public Outcome extract(DocumentText document) {
        // Forced tool choice: every attempt is guaranteed to come back as extract_invoice arguments.
        ToolChoice forced = ToolChoice.tool(ExtractionService.EXTRACT_INVOICE);
        Extraction extraction = service.withTool(document, forced, ExtractionService.invoiceTool());
        List<Issue> previous = null;

        for (int attempt = 1; ; attempt++) {
            Invoice invoice = extraction.as(Invoice.class);
            List<Issue> issues = validator.validate(invoice);
            System.out.println("  attempt " + attempt + ": " + (issues.isEmpty() ? "valid" : issues));

            if (issues.isEmpty()) {
                List<String> unsure = validator.lowConfidenceFields(invoice);
                return new Outcome(unsure.isEmpty() ? Status.ACCEPTED : Status.NEEDS_REVIEW, invoice, attempt,
                        issues, unsure);
            }
            if (issues.stream().allMatch(i -> i.kind() == Kind.MISSING)) {
                return new Outcome(Status.MISSING_DATA, invoice, attempt, issues, List.of());
            }
            if (issues.equals(previous) || attempt == MAX_ATTEMPTS) {
                return new Outcome(Status.GAVE_UP, invoice, attempt, issues, List.of());
            }
            previous = issues;
            List<String> fixable = new ArrayList<>();
            for (Issue issue : issues) {
                if (issue.kind() == Kind.FIXABLE) {
                    fixable.add(issue.field() + ": " + issue.message()); // the EXACT error, not "try again"
                }
            }
            extraction = service.retry(document, extraction.argumentsJson(), fixable, forced,
                    ExtractionService.invoiceTool());
        }
    }
}
