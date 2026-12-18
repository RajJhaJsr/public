package com.learn.claimdesk.p05_context;

import static com.learn.claimdesk.core.MockRule.rule;

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.prompt.Prompt;

import com.learn.claimdesk.core.MockRule;

/**
 * The scripted "brain" for P5. Four SIMULATION spots, each a visible rule:
 * <ul>
 * <li>Summaries lose specifics: the summarizer's reply keeps the story and drops every amount and date.</li>
 * <li>Stale context: with an old tool result in the history, the "model" answers from it instead of
 * looking again.</li>
 * <li>Lost in the middle: the "model" only notices a fact within the first or last
 * {@value #EDGE_CHARS} characters of the prompt.</li>
 * <li>Answers need the exact facts to be in the prompt: "remind me" is exact only if the numbers are there.</li>
 * </ul>
 */
public final class P05Script {

    public static final String NAME = "P05Script";
    public static final int EDGE_CHARS = 1500;

    // ------------------------------------------------------------------ stage 1: CLM-1001 over two days
    public static final String Q_STATUS_1001 = "Hi, it's Priya Shah. What's happening with my burst pipe claim CLM-1001?";
    public static final String A_STATUS_1001 = "Your claim CLM-1001 has been with the assessor since 10 December 2026. "
            + "Their visit is booked for 17 December 2026.";
    public static final String Q_WHICH_DAY = "Sorry, which day did you say the assessor is coming?";
    public static final String A_WHICH_DAY = "17 December 2026, as I mentioned earlier.";
    public static final String A_NO_HISTORY = "I'm sorry, I don't have our earlier conversation here. Which claim are you asking about?";

    // ------------------------------------------------------------------ stage 2: fork (CLM-1009) and stale (CLM-1003)
    public static final String Q_HAIL = "My car was damaged by hail, claim CLM-1009. Is it worth repairing?";
    public static final String A_HAIL = "The bodyshop estimate for claim CLM-1009 is GBP 7,750.00 and our valuation of the "
            + "car is GBP 9,200.00, so a repair is likely. If the bodyshop finds hidden damage it could become a total "
            + "loss. Shall we look at both?";
    public static final String Q_REPAIR = "Let's say it gets repaired: what would I be paid?";
    public static final String A_REPAIR = "For a repair we'd pay GBP 7,500.00: the GBP 7,750.00 estimate less your "
            + "GBP 250.00 excess, paid straight to the bodyshop.";
    public static final String Q_TOTAL_LOSS = "Suppose it's a total loss: what would I be paid?";
    public static final String A_TOTAL_LOSS = "For a total loss we'd pay GBP 8,950.00: the GBP 9,200.00 valuation less "
            + "your GBP 250.00 excess. We would then take the car for salvage.";
    public static final String A_WHICH_CLAIM = "Which claim do you mean?";

    public static final String Q_WINDSCREEN = "Where is my windscreen claim CLM-1003 up to?";
    public static final String A_WINDSCREEN = "Claim CLM-1003 is waiting for your windscreen repair quote. Once it "
            + "arrives we can move it on.";
    public static final String Q_ANY_NEWS = "Any news on my windscreen claim?";
    public static final String A_STALE = "No news yet: we're still waiting for your windscreen repair quote.";
    public static final String A_FRESH = "Yes: we have your quote and the claim has been with the assessor since "
            + "14 December 2026. They will confirm the repair next.";

    // ------------------------------------------------------------------ stage 3: a long CLM-1001 conversation
    public static final List<String> LONG_CHAT = List.of(Q_STATUS_1001,
            "The plumber's quote came to GBP 1,180.00 for the pipe and GBP 3,020.00 for the floor. Will you cover both?",
            "Do I need to be home for the visit?",
            "Can I start drying the floor out before then?",
            "Should I keep the old section of pipe?");
    public static final String Q_REMIND = "Remind me: what was the plumber's quote for the pipe, and by when will you call me back?";
    public static final String A_REMIND_EXACT = "The plumber quoted GBP 1,180.00 for the pipe (GBP 4,200.00 in total with "
            + "the floor), and we promised to call you back by 19 December 2026.";
    public static final String A_REMIND_VAGUE = "You shared the plumber's quote earlier and we'll call you back after "
            + "the assessor's visit. I don't have the exact figures in front of me: could you check the quote?";
    public static final String SUMMARY_1001 = "The customer asked about their burst pipe claim, which is with the "
            + "assessor. They shared the plumber's quote and asked whether everything is covered; the assistant explained "
            + "that the assessor decides and promised a call back after the visit. The customer asked about being at home "
            + "for the visit.";
    public static final String SUMMARY_1003 = "The customer asked where their windscreen claim stood; the assistant "
            + "said we were waiting for their repair quote.";

    // ------------------------------------------------------------------ stage 4: lookups and the excess question
    public record Lookup(String question, String claimId, String answer) {}

    public static final List<Lookup> LOOKUPS = List.of(
            new Lookup("What's the status of CLM-1001?", "CLM-1001", "CLM-1001 is with the assessor, since 10 December 2026."),
            new Lookup("And what about CLM-1002?", "CLM-1002", "CLM-1002 is settled: GBP 2,150.00 was paid."),
            new Lookup("What's the next step on CLM-1001?", "CLM-1001", "Next for CLM-1001: the assessor visit on 17 December 2026."),
            new Lookup("How much did I claim on CLM-1002?", "CLM-1002", "You claimed GBP 2,150.00 on CLM-1002."));
    public static final String Q_EXCESS = "What is my excess for the burst pipe claim?";
    public static final String A_EXCESS_EXACT = "Your excess for escape of water claims is GBP 250.00.";
    public static final String A_EXCESS_GENERIC = "Your excess is shown on your policy schedule; it depends on the type of claim.";

    // ------------------------------------------------------------------ stage 5: long-term memory
    public static final String Q_PREFERENCES = "One more thing: please text me rather than ring, and I work nights, "
            + "so no visits or calls before 2pm.";
    public static final String A_PREFERENCES = "Noted: we'll text you, and we won't call or visit before 2pm.";
    public static final String Q_HOW_NOTIFY = "When will the assessor come, and how will you let me know?";
    public static final String A_NOTIFY_REMEMBERED = "We'll text you the assessor's time slot, and we'll book it for after 2pm.";
    public static final String A_NOTIFY_GENERIC = "We'll give you a call to arrange a time for the assessor.";

    private P05Script() {
    }

    public static List<MockRule> rules() {
        List<MockRule> rules = new ArrayList<>();
        // stage 1
        rules.add(rule("status of CLM-1001: look it up").whenUserSays("burst pipe claim CLM-1001")
                .thenCallTool("get_claim", claim("CLM-1001")));
        rules.add(rule("status of CLM-1001: answer").whenLastToolResultFrom("get_claim").andUserAsked("burst pipe claim CLM-1001")
                .thenAnswer(A_STATUS_1001));
        rules.add(rule("'which day' resolved from history").whenUserSays("which day did you say").andHistoryMentions("17 December")
                .thenAnswer(A_WHICH_DAY));
        rules.add(rule("'which day' without history").whenUserSays("which day did you say").thenAnswer(A_NO_HISTORY));

        // stage 2: the fork answers need turn 1 in their history
        rules.add(rule("hail: look it up").whenUserSays("damaged by hail").thenCallTool("get_claim", claim("CLM-1009")));
        rules.add(rule("hail: answer").whenLastToolResultFrom("get_claim").andUserAsked("damaged by hail").thenAnswer(A_HAIL));
        rules.add(rule("repair option").whenUserSays("gets repaired").andHistoryMentions("7,750.00").thenAnswer(A_REPAIR));
        rules.add(rule("total-loss option").whenUserSays("total loss: what would").andHistoryMentions("9,200.00").thenAnswer(A_TOTAL_LOSS));
        rules.add(rule("options without history").whenUserSays("what would I be paid").thenAnswer(A_WHICH_CLAIM));
        rules.add(rule("windscreen: look it up").whenUserSays("windscreen claim CLM-1003 up to")
                .thenCallTool("get_claim", claim("CLM-1003")));
        rules.add(rule("windscreen: answer").whenLastToolResultFrom("get_claim").andUserAsked("windscreen claim CLM-1003 up to")
                .thenAnswer(A_WINDSCREEN));
        rules.add(rule("fresh session says re-check -> look again").whenUserSays("any news")
                .andHistoryMentions("re-check with get_claim").thenCallTool("get_claim", claim("CLM-1003")));
        rules.add(rule("SIMULATION: trusts the old tool result").whenUserSays("any news").andHistoryMentions("waiting for your windscreen repair quote")
                .thenAnswer(A_STALE));
        rules.add(rule("news from the fresh lookup").whenLastToolResultFrom("get_claim").andUserAsked("any news")
                .andToolResultMentions("WITH_ASSESSOR").thenAnswer(A_FRESH));

        // stage 3: the long conversation; turn 2 records the exact figures and the promise as case facts
        rules.add(rule("quote given -> record the facts").whenUserSays("plumber's quote came to")
                .thenCallTool("record_case_fact", "{\"name\":\"plumber's quote\",\"value\":\"GBP 1,180.00 pipe + GBP 3,020.00 floor = GBP 4,200.00\"}")
                .andCallTool("record_case_fact", "{\"name\":\"promise\",\"value\":\"a claims handler calls the customer back by 2026-12-19 with the assessor's decision\"}"));
        rules.add(rule("quote: answer").whenLastToolResultFrom("record_case_fact").andUserAsked("plumber's quote came to")
                .thenAnswer("Both parts are on your claim, GBP 4,200.00 in total. The assessor decides cover at the 17 December "
                        + "visit, and your excess is GBP 250.00. A claims handler will call you back by 19 December 2026 with the decision."));
        rules.add(rule("be home?").whenUserSays("need to be home").thenAnswer("Yes: someone over 18 needs to be there to let "
                + "the assessor in. The visit usually takes about an hour."));
        rules.add(rule("drying out?").whenUserSays("drying the floor").thenAnswer("Yes, please do. Take photos of the damage "
                + "first and keep any damaged items until the assessor has seen them."));
        rules.add(rule("keep the pipe?").whenUserSays("old section of pipe").thenAnswer("Yes, keep the damaged section of "
                + "pipe for the assessor to look at."));
        rules.add(rule("SIMULATION: exact only if the figures are in the prompt").whenUserSays("remind me")
                .andPromptMatches("prompt shows 1,180.00 and the call-back date", p -> mentions(p, "1,180.00")
                        && (mentions(p, "2026-12-19") || mentions(p, "19 December 2026")))
                .thenAnswer(A_REMIND_EXACT));
        rules.add(rule("remind me, figures gone").whenUserSays("remind me").thenAnswer(A_REMIND_VAGUE));

        // stage 4
        for (Lookup lookup : LOOKUPS) {
            rules.add(rule("lookup: " + lookup.question()).whenUserSays(lookup.question())
                    .thenCallTool("get_claim_record", claim(lookup.claimId())));
            rules.add(rule("answer: " + lookup.question()).whenLastToolResultFrom("get_claim_record")
                    .andUserAsked(lookup.question()).thenAnswer(lookup.answer()));
        }
        rules.add(rule("SIMULATION: lost in the middle").whenUserSays("my excess")
                .andPromptMatches("'GBP 250.00' within " + EDGE_CHARS + " chars of the start or end", p -> nearEdges(p, "GBP 250.00"))
                .thenAnswer(A_EXCESS_EXACT));
        rules.add(rule("excess not noticed -> generic").whenUserSays("my excess").thenAnswer(A_EXCESS_GENERIC));

        // stage 5
        rules.add(rule("lasting preferences -> remember them").whenUserSays("text me rather than ring")
                .thenCallTool("remember_about_customer", "{\"text\":\"Prefers SMS to phone calls\",\"tags\":[\"always\"]}")
                .andCallTool("remember_about_customer",
                        "{\"text\":\"Works nights: no visits or calls before 2pm\",\"tags\":[\"visit\",\"assessor\",\"call\",\"appointment\"]}"));
        rules.add(rule("preferences saved").whenLastToolResultFrom("remember_about_customer").andUserAsked("text me rather than ring")
                .thenAnswer(A_PREFERENCES));
        rules.add(rule("notify, with memories").whenUserSays("how will you let me know").andSystemSays("Prefers SMS")
                .andSystemSays("before 2pm").thenAnswer(A_NOTIFY_REMEMBERED));
        rules.add(rule("notify, without memories").whenUserSays("how will you let me know").thenAnswer(A_NOTIFY_GENERIC));
        return rules;
    }

    /** The summarizer's "model". SIMULATION: it keeps the story and drops every amount and date. */
    public static List<MockRule> summarizerRules() {
        return List.of(
                rule("SIMULATION: summary without numbers (burst pipe)").whenUserSays("burst pipe").thenAnswer(SUMMARY_1001),
                rule("SIMULATION: summary without numbers (windscreen)").whenUserSays("windscreen").thenAnswer(SUMMARY_1003));
    }

    /** All the prompt's text, system message first, as the model reads it. */
    public static String promptText(Prompt prompt) {
        StringBuilder text = new StringBuilder();
        for (Message message : prompt.getInstructions()) {
            if (message.getText() != null) {
                text.append(message.getText()).append('\n');
            }
        }
        return text.toString();
    }

    static boolean mentions(Prompt prompt, String phrase) {
        return promptText(prompt).contains(phrase);
    }

    /** SIMULATION of lost-in-the-middle: is the phrase near the start or the end of the prompt? */
    public static boolean nearEdges(Prompt prompt, String phrase) {
        String text = promptText(prompt);
        int edge = Math.min(EDGE_CHARS, text.length());
        return text.substring(0, edge).contains(phrase) || text.substring(text.length() - edge).contains(phrase);
    }

    private static String claim(String claimId) {
        return "{\"claimId\":\"" + claimId + "\"}";
    }
}
