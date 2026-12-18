package com.example.agents;

import java.util.*;
import java.util.function.BooleanSupplier;
import org.a2aproject.sdk.spec.*;
import static com.example.agents.Contracts.*;

final class TestSupport {
    static LabProperties settings(String role) {
        return new LabProperties(role,"demo","http://127.0.0.1:8081","http://127.0.0.1:8081","http://127.0.0.1:8082",
                3000,800,20,500,true,"http://127.0.0.1:11434","qwen3:8b");
    }
    static WorkOrder work(Skill skill, String order) {
        return ContextProjector.project(Fixtures.order(order), skill, UUID.randomUUID().toString(), System.currentTimeMillis()+5000);
    }
    static MessageSendParams params(WorkOrder work) { return params(work, UUID.randomUUID().toString(), null, null); }
    static MessageSendParams params(WorkOrder work, String messageId, String taskId, String contextId) {
        return MessageSendParams.builder().message(Message.builder().role(Message.Role.ROLE_USER).messageId(messageId)
                .taskId(taskId).contextId(contextId).parts(new DataPart(Json.map(work))).build())
                .configuration(MessageSendConfiguration.builder().returnImmediately(true).build()).build();
    }
    static Finding finding(Skill skill, String state) {
        return skill == Skill.DELIVERY
                ? new Finding(skill,"ORD-1001",7,Map.of("deliveryState",state,"reason","Delay","eta","2026-10-25"),
                    List.of(new Evidence("shipment:TRK-1","shipment-service","7")),"Draft","DEMO_SCRIPTED")
                : new Finding(skill,"ORD-1001",7,Map.of("deliveryState",state,"refundEligible","true","paidMinor","12900","currency","USD"),
                    List.of(new Evidence("policy:refund-v1","refund-policy-service","refund-v1"),new Evidence("order:ORD-1001","order-snapshot","7")),"Draft","DEMO_SCRIPTED");
    }
    static AgentResult success(Skill skill) { return new AgentResult(skill,Outcome.SUCCESS,"task","ctx",finding(skill,"IN_TRANSIT"),"ok"); }
    static StartRequest request(Objective objective) { return new StartRequest("ORD-1001",objective,"Explain delay and possible refund review"); }
    static void await(BooleanSupplier condition) throws InterruptedException {
        long end=System.currentTimeMillis()+6000;
        while (!condition.getAsBoolean() && System.currentTimeMillis()<end) Thread.sleep(10);
        org.junit.jupiter.api.Assertions.assertTrue(condition.getAsBoolean(),"Condition did not become true");
    }
}
