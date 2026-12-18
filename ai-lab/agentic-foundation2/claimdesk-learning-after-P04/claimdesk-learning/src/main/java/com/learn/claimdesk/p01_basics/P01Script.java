package com.learn.claimdesk.p01_basics;

import static com.learn.claimdesk.core.MockRule.rule;

import java.util.List;

import com.learn.claimdesk.core.MockRule;

/**
 * The scripted "brain" for P1. The first matching rule wins, so specific rules come before
 * general ones (formal before friendly, "history mentions" before the fallback).
 */
public final class P01Script {

    public static final String NAME = "P01Script";

    public static final String BURST_PIPE_FRIENDLY = """
            Sorry to hear about the burst pipe! Here's what to do:
            1. Turn off the water at the stop tap and switch off electrics near the leak.
            2. Take photos of the damage before you clean up.
            3. Report the claim online or call the claims line, ideally within 48 hours.

            Keep receipts for emergency repairs. Reasonable costs are usually covered.""";

    public static final String BURST_PIPE_FORMAL = """
            Please take the following steps:
            1. Isolate the water supply at the stop tap and isolate electrics near the leak.
            2. Photograph the damage before any clean-up.
            3. Submit the claim online or by telephone, preferably within 48 hours.

            Retain all receipts for emergency repairs.""";

    public static final String BURST_PIPE_TIMELINE = "For a burst pipe claim, an assessor usually contacts you "
            + "within 2 working days. Most escape-of-water claims get a decision within 10 working days "
            + "of the assessor's visit.";

    public static final String WHICH_PROCESS = "Happy to help with timings. Which process do you mean: "
            + "reporting a claim, the assessor's visit, or the repair?";

    // 509 characters (~128 tokens): long enough to hit a small max_tokens limit several times.
    public static final String STORM_GUIDE = "After storm damage to your roof: 1. Make sure everyone is "
            + "safe and stay out of rooms under the damaged area. 2. Take photos of the roof, the inside "
            + "and any fallen trees or debris. 3. Arrange a temporary cover such as a tarpaulin, and keep "
            + "the invoice. 4. Report the claim within 30 days and give the date and time of the storm. "
            + "5. Do not start permanent repairs until the assessor has seen the damage or agreed by phone. "
            + "6. If the house is unsafe to live in, ask about emergency accommodation when you report.";

    private P01Script() {
    }

    public static List<MockRule> rules() {
        return List.of(
                // SIMULATION: the model declines a fraud request. Its output is only a fragment.
                rule("decline fraud").whenUserSays("fake a police report")
                        .thenRefuse("Police reports are"),

                // SIMULATION of a system prompt steering style: the mock picks a pre-written variant.
                rule("burst pipe, formal tone").whenUserSays("burst pipe").andSystemSays("Tone: formal")
                        .thenAnswer(BURST_PIPE_FORMAL),
                rule("burst pipe").whenUserSays("burst pipe")
                        .thenAnswer(BURST_PIPE_FRIENDLY),

                // "that" can only be resolved if the earlier turn is in the prompt.
                rule("timeline, 'that' = burst pipe").whenUserSays("how long does that take")
                        .andHistoryMentions("burst pipe")
                        .thenAnswer(BURST_PIPE_TIMELINE),
                rule("timeline, 'that' unknown").whenUserSays("how long does that take")
                        .thenAnswer(WHICH_PROCESS),

                rule("storm guide, continued").whenUserSays("continue exactly where you stopped")
                        .andHistoryMentions("storm")
                        .thenContinue(STORM_GUIDE),
                rule("storm guide").whenUserSays("storm damage")
                        .thenAnswer(STORM_GUIDE));
    }
}
