package com.example.agents;

import org.springframework.stereotype.Service;
import java.util.*;
import java.util.function.BooleanSupplier;
import static com.example.agents.Contracts.*;

@Service
public class SpecialistService {
    private final LabProperties settings;
    private final Reasoner reasoner;
    public SpecialistService(LabProperties settings, Reasoner reasoner) { this.settings = settings; this.reasoner = reasoner; }
    public static class InputRequired extends RuntimeException {
        public InputRequired(String message) { super(message); }
    }
    public Finding investigate(WorkOrder work, BooleanSupplier canceled) throws InterruptedException {
        checkpoint(work, canceled);
        Finding facts = switch (work.skill()) {
            case DELIVERY -> delivery(work, canceled);
            case REFUND -> refund(work);
        };
        checkpoint(work, canceled);
        // The read tool produces authoritative structured facts. The model only explains them.
        String note = reasoner.explain(work.skill(), facts.facts(), facts.evidence());
        checkpoint(work, canceled); // Discard a model response that arrived after cancellation/deadline.
        return new Finding(facts.skill(), facts.orderId(), facts.snapshotVersion(), facts.facts(),
                facts.evidence(), note, reasoner.mode());
    }
    private Finding delivery(WorkOrder work, BooleanSupplier canceled) throws InterruptedException {
        var input = Json.convert(work.facts(), DeliveryContext.class);
        if (input.trackingId() == null || input.trackingId().isBlank()) throw new InputRequired("A tracking reference is required.");
        var shipment = Fixtures.shipment(input.trackingId()); // This agent's one scoped read tool.
        if (settings.demoFaults()) {
            long stop = System.currentTimeMillis() + shipment.demoDelayMs();
            while (System.currentTimeMillis() < stop) {
                checkpoint(work, canceled);
                Thread.sleep(Math.min(25, Math.max(1, stop - System.currentTimeMillis())));
            }
            if (shipment.demoFailure()) throw new IllegalStateException("Injected delivery failure");
        }
        return new Finding(Skill.DELIVERY, input.orderId(), input.snapshotVersion(),
                Map.of("deliveryState", shipment.state(), "reason", shipment.reason(), "eta", shipment.eta()),
                List.of(new Evidence("shipment:" + input.trackingId(), "shipment-service", "" + shipment.sourceVersion())), "", "");
    }
    private Finding refund(WorkOrder work) {
        var input = Json.convert(work.facts(), RefundContext.class);
        // Fault injection is attached to SYNTHETIC fixture IDs and is disabled for live mode instructions.
        if (settings.demoFaults() && Set.of("ORD-1003", "ORD-1006").contains(input.orderId()))
            throw new IllegalStateException("Injected policy failure");
        var policy = Fixtures.refundPolicy(); // This specialist has no shipment/contact/address lookup.
        if (!policy.version().equals(input.policyVersion()) || !policy.currency().equals(input.currency()))
            throw new InputRequired("Unsupported policy version or currency.");
        boolean eligible = input.daysLate() >= policy.minimumDaysLate() && input.paidMinor() > 0
                && input.paidMinor() <= policy.maximumPaidMinor() && !"DELIVERED".equals(input.deliveryState());
        return new Finding(Skill.REFUND, input.orderId(), input.snapshotVersion(),
                Map.of("deliveryState", input.deliveryState(), "refundEligible", "" + eligible,
                        "paidMinor", "" + input.paidMinor(), "currency", input.currency()),
                List.of(new Evidence("policy:" + policy.version(), "refund-policy-service", policy.version()),
                        new Evidence("order:" + input.orderId(), "order-snapshot", "" + input.snapshotVersion())), "", "");
    }
    static void checkpoint(WorkOrder work, BooleanSupplier canceled) throws InterruptedException {
        if (canceled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedException("Canceled");
        if (System.currentTimeMillis() >= work.deadlineEpochMs()) throw new IllegalStateException("Task deadline exceeded");
    }
}
