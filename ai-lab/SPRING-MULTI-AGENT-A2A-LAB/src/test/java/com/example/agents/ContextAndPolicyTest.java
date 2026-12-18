package com.example.agents;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.example.agents.Contracts.*;
import static com.example.agents.TestSupport.*;

class ContextAndPolicyTest {
    @Test void deliveryGetsNoMoneyOrPersonalInformation() {
        var work=work(Skill.DELIVERY,"ORD-1001");
        assertEquals(Set.of("orderId","snapshotVersion","trackingId","promisedDate","asOfDate"),work.facts().keySet());
        assertFalse(Json.write(work).contains("SYNTHETIC_PRIVATE"));
        assertFalse(Json.write(work).contains("example.invalid"));
    }
    @Test void refundGetsNoTrackingOrPersonalInformation() {
        var work=work(Skill.REFUND,"ORD-1001");
        assertEquals(Set.of("orderId","snapshotVersion","paidMinor","currency","daysLate","deliveryState","policyVersion"),work.facts().keySet());
        assertFalse(Json.write(work).contains("TRK-"));
        assertFalse(Json.write(work).contains("SYNTHETIC_PRIVATE"));
    }
    @Test void applicationDecoderRejectsExtraFields() {
        var facts=new HashMap<>(work(Skill.DELIVERY,"ORD-1001").facts()); facts.put("customerEmail","leak");
        assertThrows(RuntimeException.class,()->Json.convert(facts,DeliveryContext.class));
    }
    @Test void planCannotSkipRequiredChecks() {
        assertThrows(IllegalArgumentException.class,()->Coordinator.validatePlan(Objective.DELIVERY_AND_REFUND,new Plan(List.of(Skill.DELIVERY),"skip")));
    }
    @Test void planCannotDuplicateOrExpandPermissions() {
        assertThrows(IllegalArgumentException.class,()->Coordinator.validatePlan(Objective.DELIVERY_AND_REFUND,new Plan(List.of(Skill.DELIVERY,Skill.DELIVERY),"duplicate")));
        assertThrows(IllegalArgumentException.class,()->Coordinator.validatePlan(Objective.DELIVERY_ONLY,new Plan(List.of(Skill.DELIVERY,Skill.REFUND),"extra")));
    }
    @Test void independentPlanCanUseEitherOrdering() {
        assertDoesNotThrow(()->Coordinator.validatePlan(Objective.DELIVERY_AND_REFUND,new Plan(List.of(Skill.REFUND,Skill.DELIVERY),"independent")));
    }
    @Test void completeCoverageAllowsOnlyAReviewRecommendation() {
        var decision=Reconciler.reconcile(Objective.DELIVERY_AND_REFUND,List.of(success(Skill.DELIVERY),success(Skill.REFUND)));
        assertEquals(RunState.COMPLETED,decision.state()); assertTrue(decision.humanReviewRequired());
        assertEquals("REFUND_REVIEW_RECOMMENDED",decision.recommendation());
    }
    @Test void failureRetainsPartialValue() {
        var decision=Reconciler.reconcile(Objective.DELIVERY_AND_REFUND,List.of(success(Skill.DELIVERY),AgentResult.error(Skill.REFUND,Outcome.FAILED,"failed")));
        assertEquals(RunState.PARTIAL,decision.state()); assertEquals(List.of(Skill.REFUND),decision.missingSkills());
    }
    @Test void zeroEvidenceIsFailedNotComplete() {
        assertEquals(RunState.FAILED,Reconciler.reconcile(Objective.DELIVERY_AND_REFUND,List.of()).state());
    }
    @Test void inputRequiredIsVisible() {
        var decision=Reconciler.reconcile(Objective.DELIVERY_AND_REFUND,List.of(success(Skill.REFUND),AgentResult.error(Skill.DELIVERY,Outcome.INPUT_REQUIRED,"tracking")));
        assertEquals(RunState.NEEDS_INPUT,decision.state());
    }
    @Test void conflictingFactsCannotBeAveragedOrVotedAway() {
        var delivered=new AgentResult(Skill.DELIVERY,Outcome.SUCCESS,"task","ctx",finding(Skill.DELIVERY,"DELIVERED"),"ok");
        var decision=Reconciler.reconcile(Objective.DELIVERY_AND_REFUND,List.of(delivered,success(Skill.REFUND)));
        assertEquals(RunState.NEEDS_REVIEW,decision.state()); assertEquals(1,decision.conflicts().size());
    }
    @Test void deliveryOnlyDoesNotRequireRefund() {
        assertEquals(RunState.COMPLETED,Reconciler.reconcile(Objective.DELIVERY_ONLY,List.of(success(Skill.DELIVERY))).state());
    }
    @Test void mismatchedOrderFindingIsRejected() {
        var wrong=new Finding(Skill.DELIVERY,"ORD-9999",7,finding(Skill.DELIVERY,"IN_TRANSIT").facts(),finding(Skill.DELIVERY,"IN_TRANSIT").evidence(),"draft","demo");
        assertThrows(IllegalArgumentException.class,()->FindingVerifier.verify(work(Skill.DELIVERY,"ORD-1001"),wrong));
    }
    @Test void validFindingHasExpectedProvenance() {
        for (Skill skill:Skill.values()) assertDoesNotThrow(()->FindingVerifier.verify(work(skill,"ORD-1001"),finding(skill,"IN_TRANSIT")));
    }
    @Test void inventedEvidenceIsRejected() {
        var base=finding(Skill.DELIVERY,"IN_TRANSIT");
        var wrong=new Finding(base.skill(),base.orderId(),base.snapshotVersion(),base.facts(),List.of(new Evidence("made-up","web","1")),"note","demo");
        assertThrows(IllegalArgumentException.class,()->FindingVerifier.verify(work(Skill.DELIVERY,"ORD-1001"),wrong));
    }
    @Test void olderSourceVersionCannotMasqueradeAsCurrentEvidence() {
        var base=finding(Skill.DELIVERY,"IN_TRANSIT");
        var stale=new Finding(base.skill(),base.orderId(),base.snapshotVersion(),base.facts(),
                List.of(new Evidence("shipment:TRK-1","shipment-service","6")),"note","demo");
        assertThrows(IllegalArgumentException.class,()->FindingVerifier.verify(work(Skill.DELIVERY,"ORD-1001"),stale));
    }
    @Test void correctEvidenceIdWithWrongPolicyVersionIsRejected() {
        var base=finding(Skill.REFUND,"IN_TRANSIT");
        var wrong=new Finding(base.skill(),base.orderId(),base.snapshotVersion(),base.facts(),
                List.of(new Evidence("policy:refund-v1","refund-policy-service","refund-v0"),new Evidence("order:ORD-1001","order-snapshot","7")),"note","demo");
        assertThrows(IllegalArgumentException.class,()->FindingVerifier.verify(work(Skill.REFUND,"ORD-1001"),wrong));
    }
}
