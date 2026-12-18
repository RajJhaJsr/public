package com.example.agents;

import jakarta.validation.constraints.*;
import java.util.*;

/** Read this first. Records make the messages between agents visible and testable. */
public final class Contracts {
    private Contracts() {}
    public enum Skill { DELIVERY, REFUND }
    public enum Objective { DELIVERY_ONLY, DELIVERY_AND_REFUND }
    public enum RunState { RUNNING, COMPLETED, PARTIAL, NEEDS_INPUT, NEEDS_REVIEW, FAILED, CANCELED }
    public enum Outcome { SUCCESS, FAILED, TIMEOUT, UNAVAILABLE, INPUT_REQUIRED, INVALID_RESULT, CANCELED }

    public record StartRequest(@NotBlank @Pattern(regexp="ORD-[0-9]{4}") String orderId,
            @NotNull Objective objective, @NotBlank @Size(max=1000) String question) {}

    // Only the coordinator can load this full record. All values are synthetic lab data.
    public record OrderSnapshot(String orderId, int version, String trackingId, String promisedDate,
            String asOfDate, long paidMinor, String currency, int daysLate, String deliveryState,
            String customerEmail, String shippingAddress, String privateNotes) {}

    // Context projection is an allowlist: adding a field to OrderSnapshot cannot leak it remotely.
    public record DeliveryContext(String orderId, int snapshotVersion, String trackingId,
            String promisedDate, String asOfDate) {}
    public record RefundContext(String orderId, int snapshotVersion, long paidMinor,
            String currency, int daysLate, String deliveryState, String policyVersion) {}

    public record Plan(List<Skill> delegates, String reason) {
        public Plan { delegates = delegates == null ? List.of() : List.copyOf(delegates); }
    }
    public record WorkOrder(String schemaVersion, String runId, Skill skill, long deadlineEpochMs,
            Map<String,Object> facts) {
        public WorkOrder { facts = facts == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(facts)); }
    }
    public record Evidence(String id, String source, String version) {}
    public record Finding(Skill skill, String orderId, int snapshotVersion,
            Map<String,String> facts, List<Evidence> evidence, String draftExplanation, String reasoningMode) {
        public Finding {
            facts = facts == null ? Map.of() : Map.copyOf(facts);
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }
    }
    public record AgentResult(Skill skill, Outcome outcome, String taskId, String contextId,
            Finding finding, String detail) {
        static AgentResult error(Skill skill, Outcome outcome, String detail) {
            return new AgentResult(skill, outcome, null, null, null, detail);
        }
    }
    public record Decision(RunState state, List<Skill> missingSkills, List<String> conflicts,
            String recommendation, boolean humanReviewRequired) {}
    // Trace is an operational action log. It contains no chain-of-thought or customer text.
    public record TraceEvent(int sequence, String time, String event, Skill skill, String detail) {}
    public record RunView(String runId, String orderId, RunState state, String mode,
            Plan plan, List<AgentResult> results, Decision decision, List<TraceEvent> trajectory) {}
    public static List<Skill> required(Objective objective) {
        return objective == Objective.DELIVERY_ONLY ? List.of(Skill.DELIVERY) : List.of(Skill.DELIVERY, Skill.REFUND);
    }
}
