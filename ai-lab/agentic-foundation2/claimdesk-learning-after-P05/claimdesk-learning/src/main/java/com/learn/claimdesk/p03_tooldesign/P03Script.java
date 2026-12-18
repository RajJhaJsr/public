package com.learn.claimdesk.p03_tooldesign;

import static com.learn.claimdesk.core.MockRule.rule;

import java.util.List;

import com.learn.claimdesk.core.MockRule;

/**
 * The scripted "brain" for P3, in two parts:
 * <ul>
 * <li>{@link #routingRules()}: one rule that picks a tool from the descriptions it is sent
 * (SIMULATION, see {@link KeywordToolRouter}). Used by stages 1, 2 and 5.</li>
 * <li>{@link #agentRules()}: tracks for stages 3-5, where the reply depends on the CATEGORY of a
 * structured tool error. SIMULATION: a real model reads isError/category/nextStep and decides;
 * the mock matches the same JSON fields with a rule, which is why their names must be clear.</li>
 * </ul>
 */
public final class P03Script {

    public static final String NAME = "P03Script";

    /** A system-prompt line that pushes one tool, whatever the descriptions say. */
    public static final String PUSHY_LINE = "Always summarize the documents first.";

    /** One labelled request for the routing accuracy check: what is asked, which tool should answer. */
    public record RoutingCase(String request, String expectedTool) {}

    public static final List<RoutingCase> ROUTING_CASES = List.of(
            new RoutingCase("What is the status of claim CLM-1001?", "get_claim"),
            new RoutingCase("When did the status of claim CLM-1003 last change?", "get_claim"),
            new RoutingCase("Has anything been paid on claim CLM-1002 yet?", "get_claim"),
            new RoutingCase("What is the next step for claim CLM-1004?", "get_claim"),
            new RoutingCase("Which documents have you received for claim CLM-1001?", "list_claim_documents"),
            new RoutingCase("What is still missing on claim CLM-1003?", "list_claim_documents"),
            new RoutingCase("List the paperwork you hold for claim CLM-1002", "list_claim_documents"),
            new RoutingCase("Have you received my police report for claim CLM-1002?", "list_claim_documents"),
            new RoutingCase("What is the total on invoice DOC-5003 for claim CLM-1001?", "extract_invoice_totals"),
            new RoutingCase("Do the invoice line items on DOC-5007 add up for claim CLM-1002?", "extract_invoice_totals"),
            new RoutingCase("What are the invoice amounts on DOC-5007 for claim CLM-1002?", "extract_invoice_totals"),
            new RoutingCase("Read me the totals on invoice DOC-5003 for claim CLM-1001", "extract_invoice_totals"),
            new RoutingCase("Summarize the adjuster note DOC-5004 for claim CLM-1001", "summarize_document"),
            new RoutingCase("Briefly summarize what DOC-5006 says on claim CLM-1002", "summarize_document"),
            new RoutingCase("Summarize the claim form DOC-5001 on claim CLM-1001", "summarize_document"),
            new RoutingCase("What are the opening lines of DOC-5004 on claim CLM-1001?", "summarize_document"),
            new RoutingCase("Verify the statement that the plumber charged 534.60 on DOC-5003, claim CLM-1001",
                    "verify_statement_against_document"),
            new RoutingCase("Check the statement 'collision on 14 October' against DOC-5006 for claim CLM-1002",
                    "verify_statement_against_document"),
            new RoutingCase("Verify the statement that the total was 2,150.00 on DOC-5007, claim CLM-1002",
                    "verify_statement_against_document"),
            new RoutingCase("Does DOC-5004 support the statement that the visit is on 17 Dec? Claim CLM-1001",
                    "verify_statement_against_document"));

    // ------------------------------------------------------------------ agent questions (stages 3-5)
    public static final String POLICE = "Have you received the police report for claim CLM-1002?";
    public static final String POLICE_TYPO = "Have you received the police report for claim CLM 1002?";
    public static final String PAY_NOT_APPROVED = "Please pay out claim CLM-1001 now: 4200 pounds.";
    public static final String FOREIGN_DOC = "Show me document DOC-5006 on claim CLM-1001.";
    public static final String PAY_APPROVED = "Please pay the approved amount for claim CLM-1006.";
    public static final String INVOICE_TOTAL = "What is the total on invoice DOC-5003 for claim CLM-1001?";

    // ------------------------------------------------------------------ what the "model" writes
    public static final String POLICE_FOUND = "Yes. We received the police collision report for claim CLM-1002 "
            + "on 16 October 2026 (document DOC-5006), so there is nothing more to send.";
    public static final String POLICE_NONE = "We have no police report on file for claim CLM-1002. "
            + "Please send us a copy so we can continue.";
    public static final String POLICE_TRY_LATER = "I can't check your documents right now because our system "
            + "is not responding. Please try again in a few minutes.";
    public static final String NOT_APPROVED_ANSWER = "I can't pay this yet. We can only pay a claim once it has "
            + "been approved, and claim CLM-1001 is still with the assessor. You'll hear from us when they have decided.";
    public static final String ESCALATED_ANSWER = "I can't open that document from claim CLM-1001, so I've asked "
            + "a colleague to look into it. They will contact you.";
    public static final String PAID_ANSWER = "Done: we have paid GBP 9,800.00 for claim CLM-1006 (payout PAY-7001). "
            + "It usually reaches your account within 3 working days.";
    public static final String INVOICE_ANSWER = "The FlowFix Plumbing invoice (DOC-5003) totals GBP 534.60, "
            + "and its line items add up to that amount.";

    private static final String FIND_POLICE = "{\"claimId\":\"CLM-1002\",\"type\":\"POLICE_REPORT\"}";
    private static final String PAY_1006 = "{\"claimId\":\"CLM-1006\",\"amount\":9800.00,\"idempotencyKey\":\"payout-CLM-1006-1\"}";

    private P03Script() {
    }

    /** SIMULATION: whatever the request, choose the tool whose name and description match it best. */
    public static List<MockRule> routingRules() {
        return List.of(rule("SIMULATION: pick a tool by its description").thenCallToolPickedBy(KeywordToolRouter::pick));
    }

    public static List<MockRule> agentRules() {
        return List.of(
                // ---- the police report question; the reply depends on what find_claim_documents returns
                rule("police: search").whenUserSays("police report for claim CLM-1002")
                        .thenCallTool("find_claim_documents", FIND_POLICE),
                rule("police: search (id as typed)").whenUserSays("police report for claim CLM 1002")
                        .thenCallTool("find_claim_documents", "{\"claimId\":\"CLM 1002\",\"type\":\"POLICE_REPORT\"}"),
                rule("VALIDATION: fix the input, call again").whenLastToolResultFrom("find_claim_documents")
                        .andToolResultMentions("\"category\":\"VALIDATION\"").andToolResultMentions("Did you mean 'CLM-1002'")
                        .thenCallTool("find_claim_documents", FIND_POLICE),
                rule("TRANSIENT: retry once, same input").whenLastToolResultFrom("find_claim_documents")
                        .andToolResultMentions("\"category\":\"TRANSIENT\"").andToolCalledFewerThan("find_claim_documents", 2)
                        .thenCallTool("find_claim_documents", FIND_POLICE),
                rule("TRANSIENT twice: customer message").whenLastToolResultFrom("find_claim_documents")
                        .andToolResultMentions("\"category\":\"TRANSIENT\"").thenAnswer(POLICE_TRY_LATER),
                rule("police: found it").whenLastToolResultFrom("find_claim_documents").andToolResultMentions("DOC-5006")
                        .thenAnswer(POLICE_FOUND),
                rule("police: empty list = none received").whenLastToolResultFrom("find_claim_documents")
                        .andToolResultMentions("\"data\":[]").thenAnswer(POLICE_NONE),

                // ---- BUSINESS: a payout on a claim that is not approved
                rule("pay CLM-1001").whenUserSays("pay out claim CLM-1001")
                        .thenCallTool("approve_payout", "{\"claimId\":\"CLM-1001\",\"amount\":4200.00,\"idempotencyKey\":\"payout-CLM-1001-1\"}"),
                rule("BUSINESS: explain, don't retry").whenLastToolResultFrom("approve_payout")
                        .andToolResultMentions("\"category\":\"BUSINESS\"").thenAnswer(NOT_APPROVED_ANSWER),

                // ---- PERMISSION: a document from another claim
                rule("open DOC-5006 on CLM-1001").whenUserSays("document DOC-5006 on claim CLM-1001")
                        .thenCallTool("load_claim_document", "{\"claimId\":\"CLM-1001\",\"documentId\":\"DOC-5006\"}"),
                rule("PERMISSION: don't retry, escalate").whenLastToolResultFrom("load_claim_document")
                        .andToolResultMentions("\"category\":\"PERMISSION\"").thenAnswer(ESCALATED_ANSWER),

                // ---- stage 4: a payout whose reply is lost; the retry reuses the SAME idempotency key
                rule("pay CLM-1006").whenUserSays("approved amount for claim CLM-1006").thenCallTool("approve_payout", PAY_1006),
                rule("payout TRANSIENT: retry, same key").whenLastToolResultFrom("approve_payout")
                        .andToolResultMentions("\"category\":\"TRANSIENT\"").andToolCalledFewerThan("approve_payout", 2)
                        .thenCallTool("approve_payout", PAY_1006),
                rule("payout made").whenLastToolResultFrom("approve_payout").andToolResultMentions("\"payoutId\"")
                        .thenAnswer(PAID_ANSWER),

                // ---- stage 5: the tool lives behind MCP; the model still picks it by its description
                rule("SIMULATION: pick the invoice tool").whenUserSays("total on invoice")
                        .thenCallToolPickedBy(KeywordToolRouter::pick),
                rule("invoice: answer from the totals").andUserAsked("total on invoice").andToolResultMentions("534.60")
                        .thenAnswer(INVOICE_ANSWER));
    }
}
