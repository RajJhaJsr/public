package com.example.agents;

import org.junit.jupiter.api.*;
import org.a2aproject.sdk.spec.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.a2aproject.sdk.spec.TaskState.*;
import static com.example.agents.Contracts.*;
import static com.example.agents.TestSupport.*;

class TaskEngineTest {
    ExecutorService workers;
    TaskEngine engine;
    @BeforeEach void setup() {
        workers=LabConfiguration.pool("test",2,4);
        engine=new TaskEngine(settings("delivery"),new SpecialistService(settings("delivery"),new Reasoner.Demo()),workers);
    }
    @AfterEach void close() { workers.shutdownNow(); }
    @Test void acceptedTaskCompletesWithArtifact() throws Exception {
        Task task=engine.send(params(work(Skill.DELIVERY,"ORD-1001")));
        await(()->engine.get(task.id(),0).status().state().isFinal());
        assertEquals(TASK_STATE_COMPLETED,engine.get(task.id(),0).status().state());
        assertEquals(1,engine.get(task.id(),0).artifacts().size()); assertEquals(0,engine.get(task.id(),0).history().size());
    }
    @Test void duplicateMessageReturnsSameTask() {
        var request=params(work(Skill.DELIVERY,"ORD-1001"));
        assertEquals(engine.send(request).id(),engine.send(request).id());
    }
    @Test void traceContextTravelsSeparatelyFromBusinessFacts() {
        String trace="00-11111111111111111111111111111111-2222222222222222-01";
        Task task=engine.send(params(work(Skill.DELIVERY,"ORD-1001")),trace);
        assertEquals(trace,task.metadata().get("traceparent"));
        var data=(DataPart)task.history().get(0).parts().get(0);
        assertFalse(Json.write(data.data()).contains("traceparent"));
    }
    @Test void sameMessageIdDifferentBodyIsRejected() {
        var first=params(work(Skill.DELIVERY,"ORD-1001"),"same",null,null); engine.send(first);
        assertThrows(InvalidParamsError.class,()->engine.send(params(work(Skill.DELIVERY,"ORD-1002"),"same",null,null)));
    }
    @Test void cancelPreventsLateCompletion() throws Exception {
        Task task=engine.send(params(work(Skill.DELIVERY,"ORD-1002")));
        await(()->engine.get(task.id(),0).status().state()==TASK_STATE_WORKING);
        assertEquals(TASK_STATE_CANCELED,engine.cancel(task.id()).status().state());
        Thread.sleep(100); assertEquals(TASK_STATE_CANCELED,engine.get(task.id(),0).status().state());
        assertTrue(engine.get(task.id(),0).artifacts().isEmpty());
    }
    @Test void completedTaskCannotBeCanceled() throws Exception {
        Task task=engine.send(params(work(Skill.DELIVERY,"ORD-1001")));
        await(()->engine.get(task.id(),0).status().state().isFinal());
        assertThrows(TaskNotCancelableError.class,()->engine.cancel(task.id()));
    }
    @Test void unknownTaskDoesNotExist() { assertThrows(TaskNotFoundError.class,()->engine.get("missing",0)); }
    @Test void cannotSendRefundWorkToDeliveryAgent() { assertThrows(InvalidParamsError.class,()->engine.send(params(work(Skill.REFUND,"ORD-1001")))); }
    @Test void expiredDeadlineIsRejected() {
        var old=work(Skill.DELIVERY,"ORD-1001");
        assertThrows(InvalidParamsError.class,()->engine.send(params(new WorkOrder("1",old.runId(),old.skill(),1,old.facts()))));
    }
    @Test void unrelatedStateIsRejectedNotSilentlyIgnored() {
        var original=work(Skill.DELIVERY,"ORD-1001"); var facts=new HashMap<>(original.facts());facts.put("privateNotes","leak");
        assertThrows(InvalidParamsError.class,()->engine.send(params(new WorkOrder("1",original.runId(),original.skill(),original.deadlineEpochMs(),facts))));
    }
    @Test void missingInputCanResumeTheSameTaskAndContext() throws Exception {
        var original=work(Skill.DELIVERY,"ORD-1005"); Task task=engine.send(params(original));
        await(()->engine.get(task.id(),0).status().state()==TASK_STATE_INPUT_REQUIRED);
        var facts=new HashMap<>(original.facts()); facts.put("trackingId","TRK-5");
        var fixed=new WorkOrder("1",original.runId(),original.skill(),original.deadlineEpochMs(),facts);
        Task resumed=engine.send(params(fixed,UUID.randomUUID().toString(),task.id(),task.contextId()));
        assertEquals(task.id(),resumed.id()); assertEquals(task.contextId(),resumed.contextId());
        await(()->engine.get(task.id(),0).status().state().isFinal());
        assertEquals(TASK_STATE_COMPLETED,engine.get(task.id(),null).status().state());
        assertEquals(2,engine.get(task.id(),null).history().size());
    }
    @Test void inputRequiredFollowupCannotSwitchOrders() throws Exception {
        var original=work(Skill.DELIVERY,"ORD-1005"); Task task=engine.send(params(original));
        await(()->engine.get(task.id(),0).status().state()==TASK_STATE_INPUT_REQUIRED);
        var facts=new HashMap<>(original.facts()); facts.put("orderId","ORD-1001"); facts.put("trackingId","TRK-1");
        var wrong=new WorkOrder("1",original.runId(),original.skill(),original.deadlineEpochMs(),facts);
        assertThrows(InvalidParamsError.class,()->engine.send(params(wrong,"follow-up",task.id(),task.contextId())));
    }
    @Test void sourceFailureIsTerminalWithoutExceptionLeak() throws Exception {
        Task task=engine.send(params(work(Skill.DELIVERY,"ORD-1006")));
        await(()->engine.get(task.id(),0).status().state().isFinal());
        assertEquals(TASK_STATE_FAILED,engine.get(task.id(),0).status().state());
        assertFalse(org.a2aproject.sdk.jsonrpc.common.json.JsonUtil.toJson(engine.get(task.id(),0)).contains("Injected"));
    }
}
