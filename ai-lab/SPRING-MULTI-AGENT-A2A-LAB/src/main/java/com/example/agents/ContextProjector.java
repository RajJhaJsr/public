package com.example.agents;

import static com.example.agents.Contracts.*;

public final class ContextProjector {
    private ContextProjector() {}
    public static WorkOrder project(OrderSnapshot order, Skill skill, String runId, long deadline) {
        Object relevant = switch (skill) {
            case DELIVERY -> new DeliveryContext(order.orderId(), order.version(), order.trackingId(),
                    order.promisedDate(), order.asOfDate());
            case REFUND -> new RefundContext(order.orderId(), order.version(), order.paidMinor(),
                    order.currency(), order.daysLate(), order.deliveryState(), "refund-v1");
        };
        return new WorkOrder("1", runId, skill, deadline, Json.map(relevant));
    }
}
