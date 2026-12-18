package com.learn.claimdesk.p07_extraction;

import static com.learn.claimdesk.core.MockRule.rule;
import static com.learn.claimdesk.p07_extraction.ExtractionService.EXTRACT_INVOICE;
import static com.learn.claimdesk.p07_extraction.ExtractionService.EXTRACT_INVOICE_NAIVE;
import static com.learn.claimdesk.p07_extraction.ExtractionService.EXTRACT_METADATA;
import static com.learn.claimdesk.p07_extraction.ExtractionService.EXTRACT_POLICE_REPORT;

import java.util.List;

import org.springframework.ai.chat.prompt.Prompt;

import com.learn.claimdesk.core.MockRule;
import com.learn.claimdesk.core.ToolChoice;

/**
 * The scripted "brain" for P7. Documents are recognised by the "Document &lt;id&gt;:" line of the user message.
 * SIMULATION spots, each a visible rule:
 * <ul>
 * <li>Chatty JSON: asked for JSON in plain text, the "model" puts a sentence before it (Option A breaks).</li>
 * <li>tool_choice=auto: it describes the document in prose instead of calling a tool.</li>
 * <li>Required fields: with the naive schema it invents an invoice number, a date and zero prices.</li>
 * <li>Few-shot: without the examples it handles VAT and categories differently per layout.</li>
 * <li>Value in the wrong field (sloppy run): it reads the hourly rate as the line amount; the retry fixes it.</li>
 * </ul>
 */
public final class P07Script {

    public static final String NAME = "P07Script";
    public static final String AUTO_PROSE = "This is a police collision report (ref CP-26-104455): the third party "
            + "drove into the back of the policyholder's car at traffic lights and admitted fault.";

    private P07Script() {
    }

    public static List<MockRule> rules() {
        return rules(false);
    }

    /** Same rules, but the first read of DOC-5007 puts a value in the wrong field (stage 5). */
    public static List<MockRule> sloppyRules() {
        return rules(true);
    }

    private static List<MockRule> rules(boolean sloppy) {
        String json = "Your response should be in JSON format"; // start of BeanOutputConverter's format text
        return List.of(
                // ---- Option A: .entity() asks for JSON as TEXT
                rule("entity: plain JSON").whenUserSays(doc("DOC-5007")).whenUserSays(json)
                        .thenAnswer(P07Outputs.NORTHGATE),
                rule("entity: chatty JSON (SIMULATION)").whenUserSays(doc("EX-7001")).whenUserSays(json)
                        .thenAnswer("Here is the extracted invoice:\n" + P07Outputs.HARTLEY_NO_EXAMPLES),

                // ---- tool_choice on a document of unknown type
                rule("auto: prose (SIMULATION)").whenUserSays(doc("DOC-5006")).andPromptMatches("tool_choice=auto",
                        p -> ToolChoice.of(p).mode() == ToolChoice.Mode.AUTO).thenAnswer(AUTO_PROSE),
                rule("forced: metadata").whenUserSays(doc("DOC-5006")).andPromptMatches("forced " + EXTRACT_METADATA,
                        p -> forced(p, EXTRACT_METADATA)).thenCallTool(EXTRACT_METADATA, P07Outputs.POLICE_METADATA),
                rule("any: police schema fits").whenUserSays(doc("DOC-5006"))
                        .thenCallTool(EXTRACT_POLICE_REPORT, P07Outputs.POLICE_CLEAR),
                rule("police: unclear fault").whenUserSays(doc("EX-7004"))
                        .thenCallTool(EXTRACT_POLICE_REPORT, P07Outputs.POLICE_UNCLEAR),

                // ---- schema design
                rule("naive schema: invents (SIMULATION)").whenUserSays(doc("EX-7002"))
                        .andPromptMatches("forced " + EXTRACT_INVOICE_NAIVE, p -> forced(p, EXTRACT_INVOICE_NAIVE))
                        .thenCallTool(EXTRACT_INVOICE_NAIVE, P07Outputs.ROOFING_NAIVE),
                rule("good schema: nulls").whenUserSays(doc("EX-7002")).thenCallTool(EXTRACT_INVOICE, P07Outputs.ROOFING),
                rule("other + detail").whenUserSays(doc("EX-7003")).thenCallTool(EXTRACT_INVOICE, P07Outputs.TREE_SURGEON),

                // ---- retry: the request carries the previous extraction and the exact errors
                rule("retry: fixes the field").whenUserSays(doc("DOC-5007")).whenUserSays("Errors found by validation")
                        .thenCallTool(EXTRACT_INVOICE, P07Outputs.NORTHGATE),
                rule("sloppy first read (SIMULATION)").whenUserSays(doc("DOC-5007"))
                        .andPromptMatches("sloppy run", p -> sloppy)
                        .thenCallTool(EXTRACT_INVOICE, P07Outputs.NORTHGATE_RATE_AS_AMOUNT),

                // ---- three layouts, with and without few-shot examples
                rule("table").whenUserSays(doc("DOC-5007")).thenCallTool(EXTRACT_INVOICE, P07Outputs.NORTHGATE),
                rule("dotted list + examples").whenUserSays(doc("DOC-5003")).andSystemSays("EXAMPLE 1")
                        .thenCallTool(EXTRACT_INVOICE, P07Outputs.FLOWFIX),
                rule("dotted list, no examples (SIMULATION)").whenUserSays(doc("DOC-5003"))
                        .thenCallTool(EXTRACT_INVOICE, P07Outputs.FLOWFIX_VAT_AS_LINE),
                rule("letter + examples").whenUserSays(doc("EX-7001")).andSystemSays("EXAMPLE 1")
                        .thenCallTool(EXTRACT_INVOICE, P07Outputs.HARTLEY),
                rule("letter, no examples (SIMULATION)").whenUserSays(doc("EX-7001"))
                        .thenCallTool(EXTRACT_INVOICE, P07Outputs.HARTLEY_NO_EXAMPLES));
    }

    private static String doc(String documentId) {
        return "Document " + documentId + ":";
    }

    private static boolean forced(Prompt prompt, String toolName) {
        return toolName.equals(ToolChoice.of(prompt).toolName());
    }
}
