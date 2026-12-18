package com.example.agents;

import java.util.*;
import static com.example.agents.Contracts.*;

/** Fan-in is not string concatenation. Check coverage, compare overlapping facts, then decide. */
public final class Reconciler {
    private Reconciler() {}
    public static Decision reconcile(Objective objective, List<AgentResult> results) {
        Map<Skill,Finding> usable = new EnumMap<>(Skill.class);
        for (AgentResult result : results) if (result.outcome() == Outcome.SUCCESS) usable.put(result.skill(), result.finding());
        List<Skill> missing = required(objective).stream().filter(s -> !usable.containsKey(s)).toList();
        List<String> conflicts = new ArrayList<>();
        Finding delivery = usable.get(Skill.DELIVERY), refund = usable.get(Skill.REFUND);
        if (delivery != null && refund != null
                && !Objects.equals(delivery.facts().get("deliveryState"), refund.facts().get("deliveryState"))) {
            conflicts.add("Delivery source reports " + delivery.facts().get("deliveryState")
                    + "; the refund check used " + refund.facts().get("deliveryState") + ". Refresh the order snapshot and recheck policy.");
        }
        if (!conflicts.isEmpty()) return new Decision(RunState.NEEDS_REVIEW, missing, conflicts, "RESOLVE_CONFLICT_BEFORE_RECOMMENDING_REFUND", true);
        if (!missing.isEmpty()) {
            boolean needsInput = results.stream().anyMatch(r -> r.outcome() == Outcome.INPUT_REQUIRED);
            return new Decision(needsInput ? RunState.NEEDS_INPUT : usable.isEmpty() ? RunState.FAILED : RunState.PARTIAL,
                    missing, List.of(), "KEEP_AVAILABLE_FINDINGS_AND_REQUEST_MISSING_CHECKS", true);
        }
        String recommendation = objective == Objective.DELIVERY_ONLY ? "DELIVERY_EXPLAINED"
                : "true".equals(refund.facts().get("refundEligible")) ? "REFUND_REVIEW_RECOMMENDED" : "REFUND_NOT_SUPPORTED_BY_LAB_POLICY";
        return new Decision(RunState.COMPLETED, List.of(), List.of(), recommendation, true);
    }
}
