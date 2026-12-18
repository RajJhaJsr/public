package com.learn.claimdesk.p02_loop;

import static com.learn.claimdesk.core.MockRule.rule;

import java.util.List;

import com.learn.claimdesk.core.MockRule;

/**
 * The scripted "brain" for P2. Each conversation is a track of rules: the first call matches the
 * user's question (whenUserSays); every later call matches the tool result that just came back
 * (whenLastToolResultFrom) plus the question that started the turn (andUserAsked).
 * <p>
 * SIMULATION: a real model chooses the next tool by reading the tool descriptions and the results
 * so far. The mock follows a fixed track, but only moves on when the expected result has arrived.
 */
public final class P02Script {

    public static final String NAME = "P02Script";

    // ------------------------------------------------------------------ questions
    public static final String STATUS_BY_ID = "What is the status of claim CLM-1001?";
    /** Letter O instead of zero: get_claim throws, and the error goes back to the model as a tool result. */
    public static final String TYPO_ID = "What is the status of claim CLM-1O01?";
    public static final String BURST_PIPE = "Hi, it's priya.shah@example.com. What's happening with my burst pipe claim?";
    public static final String ALL_CLAIMS = "I'm priya.shah@example.com. What's happening with all my claims?";
    public static final String CAR_CLAIM = "I'm priya.shah@example.com. What's happening with my car claim?";
    public static final String KEEP_CHECKING = "Keep checking claim CLM-1001 until it is settled.";

    // ------------------------------------------------------------------ what the "model" writes
    public static final String STATUS_ANSWER = "Claim CLM-1001 (the burst pipe in your kitchen) has been with "
            + "the assessor since 10 December 2026. The assessor visit is booked for 17 December.";
    public static final String TYPO_ANSWER = "I couldn't find a claim numbered CLM-1O01. Could you check the "
            + "number? Claim numbers are CLM- followed by four digits, for example CLM-1001.";
    /** Text sent in the SAME reply as a tool call. */
    public static final String LOOKING_UP = "Let me look up your account.";
    /** Also sent together with a tool call: "done" here does not mean finished. */
    public static final String DONE_INTERIM = "Done, I've found your claim. Now let me check which documents we have.";
    public static final String BURST_PIPE_ANSWER = "Your burst pipe claim CLM-1001 has been with the assessor "
            + "since 10 December 2026, and the visit is booked for 17 December. We have your claim form, the "
            + "photos of the kitchen and the emergency plumber's invoice, so we need nothing else right now.";
    public static final String ALL_CLAIMS_ANSWER = """
            You have two claims with us:
            - CLM-1001, burst pipe (home): with the assessor since 10 December 2026; visit booked for 17 December.
            - CLM-1002, rear-end collision (motor): settled on 20 November 2026; we paid GBP 2,150.00.""";
    public static final String CAR_ANSWER = "Your car claim CLM-1002 (the rear-end collision) was settled on "
            + "20 November 2026 and we paid GBP 2,150.00. The claim is now closed.";

    private static final String PRIYA = "{\"email\":\"priya.shah@example.com\"}";
    private static final String CLM_1001 = "{\"claimId\":\"CLM-1001\"}";
    private static final String CLM_1002 = "{\"claimId\":\"CLM-1002\"}";

    private P02Script() {
    }

    public static List<MockRule> rules() {
        return List.of(
                // ---- stage 1: one round trip
                rule("by id: ask for get_claim").whenUserSays("status of claim CLM-1001")
                        .thenCallTool("get_claim", CLM_1001),
                rule("by id: answer from the result").whenLastToolResultFrom("get_claim")
                        .andUserAsked("status of claim CLM-1001").andToolResultMentions("WITH_ASSESSOR")
                        .thenAnswer(STATUS_ANSWER),

                // ---- stage 3b: the tool throws; SIMULATION of a model reading the error and asking back
                rule("typo: ask for get_claim").whenUserSays("status of claim CLM-1O01")
                        .thenCallTool("get_claim", "{\"claimId\":\"CLM-1O01\"}"),
                rule("typo: react to the error").whenLastToolResultFrom("get_claim")
                        .andUserAsked("CLM-1O01").andToolResultMentions("No claim with id")
                        .thenAnswer(TYPO_ANSWER),

                // ---- stage 2: several steps; each reply depends on what the last tool returned
                rule("burst pipe: find the policyholder").whenUserSays("burst pipe claim")
                        .withText(LOOKING_UP).thenCallTool("get_policyholder", PRIYA),
                rule("burst pipe: open the home claim").whenLastToolResultFrom("get_policyholder")
                        .andUserAsked("burst pipe claim").andToolResultMentions("Burst pipe")
                        .thenCallTool("get_claim", CLM_1001),
                rule("burst pipe: check the documents").whenLastToolResultFrom("get_claim")
                        .andUserAsked("burst pipe claim")
                        .withText(DONE_INTERIM).thenCallTool("list_claim_documents", CLM_1001),
                rule("burst pipe: answer").whenLastToolResultFrom("list_claim_documents")
                        .andUserAsked("burst pipe claim")
                        .thenAnswer(BURST_PIPE_ANSWER),

                // ---- stage 3a: two independent lookups -> two tool calls in ONE reply
                rule("all claims: find the policyholder").whenUserSays("all my claims")
                        .thenCallTool("get_policyholder", PRIYA),
                rule("all claims: open both at once").whenLastToolResultFrom("get_policyholder")
                        .andUserAsked("all my claims")
                        .thenCallTool("get_claim", CLM_1001).andCallTool("get_claim", CLM_1002),
                rule("all claims: answer").whenLastToolResultFrom("get_claim").andUserAsked("all my claims")
                        .thenAnswer(ALL_CLAIMS_ANSWER),

                // ---- stage 4: a different question; SIMULATION of picking the MOTOR claim from the list
                rule("car: find the policyholder").whenUserSays("my car claim")
                        .thenCallTool("get_policyholder", PRIYA),
                rule("car: open the motor claim").whenLastToolResultFrom("get_policyholder")
                        .andUserAsked("my car claim").andToolResultMentions("MOTOR")
                        .thenCallTool("get_claim", CLM_1002),
                rule("car: answer").whenLastToolResultFrom("get_claim").andUserAsked("my car claim")
                        .thenAnswer(CAR_ANSWER),

                // ---- stages 4-5: SIMULATION of a stuck model. andUserAsked stays true after every tool
                // result, so this rule matches forever and the model asks for get_claim again and again.
                rule("stuck: check again").andUserAsked("keep checking")
                        .thenCallTool("get_claim", CLM_1001));
    }
}
