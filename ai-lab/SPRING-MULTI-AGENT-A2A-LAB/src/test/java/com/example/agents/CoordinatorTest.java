package com.example.agents;

import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.example.agents.Contracts.*;
import static com.example.agents.TestSupport.*;

class CoordinatorTest {
    ExecutorService main, fanout;
    @BeforeEach void setup() { main=LabConfiguration.pool("main",2,4); fanout=LabConfiguration.pool("fanout",4,8); }
    @AfterEach void close() { main.shutdownNow();fanout.shutdownNow(); }
    Coordinator coordinator(Reasoner reasoner, Delegator delegator) { return new Coordinator(reasoner,delegator,settings("coordinator"),main,fanout); }
    @Test void fanOutIsConcurrentNotSequential() throws Exception {
        CountDownLatch entered=new CountDownLatch(2);
        AtomicBoolean overlapped=new AtomicBoolean(true);
        var c=coordinator(new Reasoner.Demo(),(work,cancel,trace)->{
            entered.countDown();
            try { if (!entered.await(2,TimeUnit.SECONDS)) overlapped.set(false); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return success(work.skill());
        });
        var run=c.start("concurrency",request(Objective.DELIVERY_AND_REFUND));
        await(()->c.get(run.runId()).state()!=RunState.RUNNING);
        assertTrue(overlapped.get()); assertEquals(RunState.COMPLETED,c.get(run.runId()).state());
    }
    @Test void trajectoryChecksPartialOrderNotArbitraryThreadOrder() throws Exception {
        var c=coordinator(new Reasoner.Demo(),(work,cancel,trace)->success(work.skill()));
        var started=c.start("trajectory",request(Objective.DELIVERY_AND_REFUND));
        await(()->c.get(started.runId()).state()!=RunState.RUNNING);
        var events=c.get(started.runId()).trajectory();
        int plan=seq(events,"PLAN_VALIDATED",null),reconcile=seq(events,"RECONCILE",null);
        for (Skill skill:Skill.values()) {
            assertTrue(plan<seq(events,"CONTEXT_PROJECTED",skill));
            assertTrue(seq(events,"CONTEXT_PROJECTED",skill)<seq(events,"DELEGATE",skill));
            assertTrue(seq(events,"DELEGATE",skill)<seq(events,"RESULT",skill));
            assertTrue(seq(events,"RESULT",skill)<reconcile);
        }
        assertTrue(reconcile<seq(events,"COMPLETENESS_CHECKED",null));
        assertTrue(seq(events,"COMPLETENESS_CHECKED",null)<seq(events,"FINISHED",null));
    }
    @Test void invalidModelPlanFallsBackWithoutSkippingWork() throws Exception {
        Reasoner bad=new Reasoner.Demo() {
            @Override public Plan plan(Objective objective,String question) { return new Plan(List.of(Skill.DELIVERY),"skip refund"); }
        };
        var c=coordinator(bad,(work,cancel,trace)->success(work.skill()));
        var started=c.start("bad-model-plan",request(Objective.DELIVERY_AND_REFUND));
        await(()->c.get(started.runId()).state()!=RunState.RUNNING);
        var run=c.get(started.runId()); assertEquals(2,run.results().size());
        assertTrue(run.trajectory().stream().anyMatch(e->e.event().equals("PLAN_FALLBACK")));
    }
    @Test void oneExceptionCannotEraseTheOtherFinding() throws Exception {
        var c=coordinator(new Reasoner.Demo(),(work,cancel,trace)->{
            if (work.skill()==Skill.REFUND) throw new RuntimeException("agent failed"); return success(work.skill());
        });
        var started=c.start("partial",request(Objective.DELIVERY_AND_REFUND));
        await(()->c.get(started.runId()).state()!=RunState.RUNNING);
        var run=c.get(started.runId()); assertEquals(RunState.PARTIAL,run.state());
        assertEquals(1,run.results().stream().filter(r->r.outcome()==Outcome.SUCCESS).count());
    }
    @Test void clientRetryDoesNotScheduleAnotherInvestigation() {
        var calls=new AtomicInteger();
        var c=coordinator(new Reasoner.Demo(),(work,cancel,trace)->{calls.incrementAndGet();return success(work.skill());});
        var request=request(Objective.DELIVERY_ONLY);
        assertEquals(c.start("same",request).runId(),c.start("same",request).runId());
        assertThrows(Coordinator.Conflict.class,()->c.start("same",request(Objective.DELIVERY_AND_REFUND)));
    }
    @Test void cancellationCannotBeOverwrittenByLateResults() throws Exception {
        var entered=new CountDownLatch(2);var released=new CountDownLatch(1);
        var c=coordinator(new Reasoner.Demo(),(work,cancel,trace)->{
            entered.countDown();try {released.await(2,TimeUnit.SECONDS);} catch(InterruptedException e){Thread.currentThread().interrupt();}
            return success(work.skill());
        });
        var run=c.start("cancel",request(Objective.DELIVERY_AND_REFUND));
        assertTrue(entered.await(2,TimeUnit.SECONDS)); c.cancel(run.runId()); released.countDown();
        await(()->c.get(run.runId()).results().size()==2);
        assertEquals(RunState.CANCELED,c.get(run.runId()).state());
        assertTrue(c.get(run.runId()).trajectory().stream().noneMatch(e->e.event().equals("FINISHED")));
    }
    @Test void noRefundDelegationForDeliveryOnly() throws Exception {
        var called=ConcurrentHashMap.<Skill>newKeySet();
        var c=coordinator(new Reasoner.Demo(),(work,cancel,trace)->{called.add(work.skill());return success(work.skill());});
        var run=c.start("minimal",request(Objective.DELIVERY_ONLY));
        await(()->c.get(run.runId()).state()!=RunState.RUNNING);
        assertEquals(Set.of(Skill.DELIVERY),called);
    }
    @Test void joinDeadlineProtectsAgainstAnAdapterThatNeverReturns() throws Exception {
        var p=new LabProperties("coordinator","demo","http://127.0.0.1:8080","http://127.0.0.1:8081","http://127.0.0.1:8082",
                500,100,20,500,true,"http://127.0.0.1:11434","unused");
        var c=new Coordinator(new Reasoner.Demo(),(work,cancel,trace)->{
            try {Thread.sleep(10000);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            return success(work.skill());
        },p,main,fanout);
        var run=c.start("join-limit",request(Objective.DELIVERY_ONLY));
        await(()->c.get(run.runId()).state()!=RunState.RUNNING);
        assertEquals(Outcome.TIMEOUT,c.get(run.runId()).results().get(0).outcome());
        assertEquals(RunState.FAILED,c.get(run.runId()).state());
    }
    private int seq(List<TraceEvent> events,String event,Skill skill) {
        return events.stream().filter(e->e.event().equals(event)&&e.skill()==skill).findFirst().orElseThrow().sequence();
    }
}
