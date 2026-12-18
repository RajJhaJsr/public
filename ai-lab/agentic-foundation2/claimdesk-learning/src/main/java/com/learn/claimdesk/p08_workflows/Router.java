package com.learn.claimdesk.p08_workflows;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;

import com.learn.claimdesk.core.Domain.ClosedDecision;
import com.learn.claimdesk.p08_workflows.Findings.Finding;
import com.learn.claimdesk.p08_workflows.Findings.StepResult;

/**
 * Routing: classify first (one cheap call), then send the case to a prompt written for that kind of claim, on a
 * model tier that fits its difficulty. A windscreen claim does not need the strongest model; a water claim with
 * exclusions does. Specialised prompts stay short because each one covers one kind of claim.
 */
public class Router {

    public enum Route {
        MOTOR_GLASS, MOTOR_COLLISION, HOME_WATER, HOME_STORM, OTHER
    }

    public record Routed(String claimId, Route route, String model, List<Finding> findings) {
    }

    /** What each specialised reviewer looks at first. One focused paragraph per route. */
    private static final Map<Route, String> FOCUS = Map.of(
            Route.MOTOR_GLASS, "Windscreen and window claims: check the glass excess (50) and that the invoice is for glass only.",
            Route.MOTOR_COLLISION, "Collision claims: check for wear and tear or mechanical failure (excluded, 7.3) "
                    + "and that a decline letter explains why in plain words.",
            Route.HOME_WATER, "Escape of water: sudden vs gradual (gradual leaks excluded, 3.4), the excess (250), "
                    + "and invoices from restoration firms.",
            Route.HOME_STORM, "Storm: gusts must reach 55 mph; fences are covered only in a storm. Excess 100.",
            Route.OTHER, "General review of cover, amount and letter.");

    // Model tiering: the cheap tier for easy, high-volume work; the everyday tier for judgement calls.
    private static final Map<Route, String> TIER = Map.of(
            Route.MOTOR_GLASS, "mock-haiku", Route.MOTOR_COLLISION, "mock-sonnet", Route.HOME_WATER, "mock-sonnet",
            Route.HOME_STORM, "mock-sonnet", Route.OTHER, "mock-sonnet");

    static final String CLASSIFIER_MODEL = "mock-haiku";

    private final ChatModel model;

    public Router(ChatModel model) {
        this.model = model;
    }

    /**
     * Step 1: classify free text with the cheap model. Asked for ONE label; anything else falls back to OTHER
     * instead of failing, so a confused classifier still gets a (general) review.
     */
    public Route classify(ClosedDecision decision) {
        String labels = String.join(", ", List.of(Route.values()).stream().map(Enum::name).toList());
        String reply = ChatClient.create(model).prompt()
                .system("ROLE: classifier\nClassify the claim. Reply with exactly one label: " + labels)
                .user("Claim " + decision.claimId() + ": " + decision.description())
                .options(ChatOptions.builder().model(CLASSIFIER_MODEL).maxTokens(10)) // a label needs few tokens
                .call().content();
        String label = reply == null ? "" : reply.trim().toUpperCase(Locale.ROOT);
        return Set.of(labels.split(", ")).contains(label) ? Route.valueOf(label) : Route.OTHER;
    }

    /**
     * When the data ALREADY carries the category, route in code: free, instant and never wrong.
     * A classifier call is only worth it for unstructured input (emails, notes, documents).
     */
    public static Route routeInCode(ClosedDecision decision) {
        return switch (decision.peril()) {
            case "GLASS" -> Route.MOTOR_GLASS;
            case "COLLISION" -> Route.MOTOR_COLLISION;
            case "ESCAPE_OF_WATER" -> Route.HOME_WATER;
            case "STORM" -> Route.HOME_STORM;
            default -> Route.OTHER;
        };
    }

    /** Step 2: the specialised review, on the tier chosen for the route. */
    public Routed review(ClosedDecision decision) {
        Route route = classify(decision);
        String tier = TIER.get(route);
        String system = "ROLE: qa-reviewer\nFOCUS (" + route + "): " + FOCUS.get(route) + "\n"
                + ReviewCriteria.explicit(Set.of(ReviewCriteria.TONE));
        StepResult result = ChatClient.create(model).prompt().system(system)
                .user(ReviewChain.caseFile(decision) + "\n" + ReviewChain.POLICY_SCHEDULE)
                .options(ChatOptions.builder().model(tier))
                .call().entity(StepResult.class);
        return new Routed(decision.claimId(), route, tier, result.findings());
    }
}
