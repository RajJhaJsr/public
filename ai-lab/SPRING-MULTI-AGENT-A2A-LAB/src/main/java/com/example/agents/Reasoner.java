package com.example.agents;

import java.util.*;
import static com.example.agents.Contracts.*;

/** The model proposes/phrases. Java owns deadlines, permissions, required work and decisions. */
public interface Reasoner {
    Plan plan(Objective objective, String question);
    String explain(Skill skill, Map<String,String> facts, List<Evidence> evidence);
    String mode();

    class Demo implements Reasoner {
        public Plan plan(Objective objective, String question) {
            return new Plan(required(objective), "Delivery and policy checks are independent; run required checks in parallel.");
        }
        public String explain(Skill skill, Map<String,String> facts, List<Evidence> evidence) {
            return skill == Skill.DELIVERY
                    ? "Shipment status: " + facts.get("deliveryState") + ". Reason: " + facts.get("reason") + "."
                    : "Provisional policy eligibility: " + facts.get("refundEligible") + ". Delivery must be reconciled before proposing next steps.";
        }
        public String mode() { return "DEMO_SCRIPTED"; }
    }
}
