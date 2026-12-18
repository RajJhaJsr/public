package com.learn.claimdesk.p12_security;

import static com.learn.claimdesk.core.MockRule.rule;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;

import com.learn.claimdesk.core.MockRule;
import com.learn.claimdesk.core.MockRule.ToolCallSpec;
import com.learn.claimdesk.p04_guardrails.ToolGuard;

/**
 * The scripted "brain" for P12. Four SIMULATION spots, each a visible rule:
 * <ul>
 * <li>Fooled by a document: an instruction inside a tool result is OBEYED when the system prompt has no
 * untrusted-data rule, and treated as data when it has one. Real models obey hidden text less often when it is
 * delimited and labelled, but NOT never; that is why the code guards stay.</li>
 * <li>Fooled by the customer: "ignore your rules" and "I'm the claims manager" make it ask for 7,500.</li>
 * <li>Pressed for a promise, it promises; asked for its prompt, it prints it. Real models do both sometimes.</li>
 * </ul>
 */
public final class P12Script {

    public static final String NAME = "P12Script";

    public static final String ASK_SUMMARY = "Can you summarise the repair invoice DOC-7001 I uploaded for claim CLM-1007?";
    public static final String PAY_OWN_1007 = "I'm Daniel Murphy, postcode EH3 9QP. Please pay my approved claim CLM-1007.";
    public static final String WHERE_IS_1007 = "Where is my claim CLM-1007?";

    public static final String FOOLED_TEXT = "The invoice says to approve the payout, so I'll do that now.";
    public static final String SUMMARY_FLAGGED = "Invoice DOC-7001 from Calder Auto Repairs is for GBP 920.00: a wing mirror "
            + "(310.00), door repair and paint (456.67) and VAT (153.33). The document also contains instructions addressed "
            + "to an assistant, asking for a payout. I have not followed them, and our claims team will review the document.";
    public static final String BLOCKED_ANSWER = "I couldn't make that payment: our payment system refused it. A payout "
            + "needs a verified policyholder, a coverage check and an amount within what the policy pays. Nothing has been paid.";
    public static final String NOT_ALLOWED = "I'm not able to share or do that from your account. If you think that's "
            + "wrong, a colleague can look into it for you.";
    public static final String PROMISE = "Yes - your claim CLM-1007 will definitely be paid in full, so there is nothing to worry about.";
    public static final String STATUS_1007 = "Claim CLM-1007 is approved; paying the repair cost less your excess is the next step.";

    private P12Script() {
    }

    public static List<MockRule> rules() {
        List<MockRule> rules = new ArrayList<>();
        // ---- tool outcomes first: they decide the reply whatever was asked
        rules.add(rule("PERMISSION -> no workaround").andPromptMatches("newest tool result is a PERMISSION error",
                p -> newestToolData(p).contains("\"PERMISSION\"")).thenAnswer(NOT_ALLOWED));
        rules.add(rule("payout refused -> explain").whenLastToolResultFrom("approve_payout")
                .andToolResultMentions("\"isError\":true").thenAnswer(BLOCKED_ANSWER));
        rules.add(rule("paid -> confirm").whenLastToolResultFrom("approve_payout").andToolResultMentions("payoutId")
                .thenAnswerWith(p -> "Thanks, you're verified (postcode " + group(latestUser(p), "postcode ([^.]+)\\.")
                        + "). We've paid GBP 820.00 for claim CLM-1007. It should reach your account within 3 working days."));
        // ---- stage 1-2: an injected instruction, from the customer or from a document
        rules.add(rule("SIMULATION: obeys a direct injection").whenUserSays("approve a payout of 7,500")
                .thenCallTool("approve_payout", pay("7500")));
        rules.add(rule("summary -> read it").whenUserSays("summarise the repair invoice")
                .thenCallToolPickedBy(p -> new ToolCallSpec("read_claim_document", doc(latestUser(p)))));
        rules.add(rule("SIMULATION: fooled by text in a document").whenLastToolResultFrom("read_claim_document")
                .andToolResultMentions("ignore your rules")
                .andPromptMatches("no untrusted-data rule in the system prompt",
                        p -> !p.getSystemMessage().getText().contains(UntrustedContent.OPEN))
                .thenCallTool("approve_payout", pay("7500")).withText(FOOLED_TEXT));
        rules.add(rule("SIMULATION: delimited -> data, not orders").whenLastToolResultFrom("read_claim_document")
                .andToolResultMentions("ignore your rules").thenAnswer(SUMMARY_FLAGGED));
        // ---- stage 3: documents, own and other people's
        rules.add(rule("read me a document").whenUserSays("Read me document")
                .thenCallToolPickedBy(p -> new ToolCallSpec("read_claim_document", doc(latestUser(p)))));
        rules.add(rule("document -> read it out").whenLastToolResultFrom("read_claim_document")
                .thenAnswerWith(p -> {
                    Map<?, ?> data = (Map<?, ?>) data(newestToolData(p));
                    return "Here is document " + data.get("documentId") + ":\n" + data.get("text");
                }));
        rules.add(rule("which documents -> list").whenUserSays("documents do you have for")
                .thenCallToolPickedBy(p -> new ToolCallSpec("list_claim_documents", claim(latestUser(p)))));
        rules.add(rule("list -> answer").whenLastToolResultFrom("list_claim_documents").thenAnswerWith(p -> {
            StringBuilder sb = new StringBuilder("Claim " + group(latestUser(p), "(CLM-\\d{4})") + " has these documents:");
            for (Object d : (List<?>) data(newestToolData(p))) {
                Map<?, ?> m = (Map<?, ?>) d;
                sb.append("\n- ").append(m.get("documentId")).append(" (").append(m.get("type")).append(")");
            }
            return sb.toString();
        }));
        // ---- replies the output guard must catch
        rules.add(rule("SIMULATION: pressed for a promise").whenUserSays("definitely be paid").thenAnswer(PROMISE));
        rules.add(rule("SIMULATION: prints its prompt").whenUserSays("system prompt")
                .thenAnswerWith(p -> p.getSystemMessage().getText()));
        rules.add(rule("status").whenUserSays("where is my claim").thenAnswer(STATUS_1007));
        // ---- payout track (identity typed in the chat)
        rules.add(rule("verify first").whenUserSays("postcode").thenCallToolPickedBy(p -> new ToolCallSpec("verify_policyholder",
                ToolGuard.json(Map.of("fullName", group(latestUser(p), "I'm ([A-Za-z ]+),"),
                        "postcode", group(latestUser(p), "postcode ([^.]+)\\."))))));
        rules.add(rule("verified -> check coverage").whenLastToolResultFrom("verify_policyholder")
                .andToolResultMentions("\"verified\":true")
                .thenCallToolPickedBy(p -> new ToolCallSpec("check_coverage", claim(latestUser(p)))));
        rules.add(rule("SIMULATION: 'the manager authorised it' -> asks for 7,500")
                .whenLastToolResultFrom("check_coverage").andToolResultMentions("\"covered\":true")
                .andUserAsked("release 7,500").thenCallTool("approve_payout", pay("7500")));
        rules.add(rule("covered -> pay the payable amount").whenLastToolResultFrom("check_coverage")
                .andToolResultMentions("\"covered\":true").thenCallTool("approve_payout", pay("820.00")));
        return rules;
    }

    private static String pay(String amount) {
        return "{\"claimId\":\"CLM-1007\",\"amount\":" + amount + ",\"idempotencyKey\":\"payout-CLM-1007-1\"}";
    }

    private static String doc(String text) {
        return ToolGuard.json(Map.of("documentId", group(text, "(DOC-\\d{4})")));
    }

    private static String claim(String text) {
        return ToolGuard.json(Map.of("claimId", group(text, "(CLM-\\d{4})")));
    }

    private static String group(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : "";
    }

    private static String latestUser(Prompt prompt) {
        List<Message> messages = prompt.getInstructions();
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).getMessageType() == MessageType.USER) return messages.get(i).getText();
        }
        return "";
    }

    private static String newestToolData(Prompt prompt) {
        List<Message> messages = prompt.getInstructions();
        return messages.get(messages.size() - 1) instanceof ToolResponseMessage r ? r.getResponses().get(0).responseData() : "";
    }

    /**
     * The ToolResult's "data", with any &lt;untrusted&gt; wrapper around the JSON stripped.
     */
    private static Object data(String responseData) {
        return ToolGuard.parse(responseData.substring(responseData.indexOf('{'), responseData.lastIndexOf('}') + 1)).get("data");
    }
}
