package com.example.agents;

import java.util.*;
import static com.example.agents.Contracts.*;

/** Verify identity, shape and provenance before aggregation. This is not an LLM quality judge. */
public final class FindingVerifier {
    private FindingVerifier() {}
    public static void verify(WorkOrder work, Finding finding) {
        if (finding == null || finding.skill() != work.skill()
                || !Objects.equals(finding.orderId(), work.facts().get("orderId"))
                || finding.snapshotVersion() != ((Number)work.facts().get("snapshotVersion")).intValue()
                || finding.evidence().isEmpty() || finding.evidence().size() > 3
                || finding.draftExplanation() == null || finding.draftExplanation().length() > 2000)
            throw new IllegalArgumentException("Finding identity or schema mismatch");
        if (!Set.of("IN_TRANSIT", "DELIVERED").contains(finding.facts().getOrDefault("deliveryState", "")))
            throw new IllegalArgumentException("Missing delivery state");
        if (work.skill() == Skill.DELIVERY) {
            var expected = new HashSet<>(List.of("deliveryState", "reason", "eta"));
            if (!finding.facts().keySet().equals(expected) || finding.evidence().size() != 1
                    || !finding.evidence().get(0).id().equals("shipment:" + work.facts().get("trackingId"))
                    || !finding.evidence().get(0).source().equals("shipment-service")) throw new IllegalArgumentException("Invalid delivery evidence");
            int sourceVersion = Integer.parseInt(finding.evidence().get(0).version());
            if (sourceVersion < finding.snapshotVersion()) throw new IllegalArgumentException("Stale shipment evidence");
            java.time.LocalDate.parse(finding.facts().get("eta"));
            if (finding.facts().get("reason").isBlank() || finding.facts().get("reason").length() > 500)
                throw new IllegalArgumentException("Invalid delivery reason");
        } else {
            if (!finding.facts().keySet().equals(Set.of("deliveryState", "refundEligible", "paidMinor", "currency"))
                    || !Set.of("true", "false").contains(finding.facts().get("refundEligible"))
                    || !Objects.equals(finding.facts().get("currency"), work.facts().get("currency"))
                    || !finding.facts().get("paidMinor").equals(work.facts().get("paidMinor").toString())
                    || !finding.facts().get("deliveryState").equals(work.facts().get("deliveryState")))
                throw new IllegalArgumentException("Invalid refund facts");
            Set<String> ids = new HashSet<>();
            finding.evidence().forEach(e -> ids.add(e.id()));
            if (finding.evidence().size() != 2 || !ids.equals(Set.of("policy:" + work.facts().get("policyVersion"), "order:" + finding.orderId())))
                throw new IllegalArgumentException("Invalid refund evidence");
            for (var evidence : finding.evidence()) {
                boolean policy = evidence.id().startsWith("policy:");
                String source = policy ? "refund-policy-service" : "order-snapshot";
                String version = policy ? work.facts().get("policyVersion").toString() : "" + finding.snapshotVersion();
                if (!source.equals(evidence.source()) || !version.equals(evidence.version()))
                    throw new IllegalArgumentException("Refund provenance mismatch");
            }
        }
        for (var e : finding.evidence())
            if (e.version() == null || e.version().isBlank() || e.source() == null || e.source().isBlank())
                throw new IllegalArgumentException("Missing evidence version");
    }
}
