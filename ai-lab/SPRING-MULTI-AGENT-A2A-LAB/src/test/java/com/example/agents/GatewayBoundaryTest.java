package com.example.agents;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.a2aproject.sdk.spec.*;
import org.a2aproject.sdk.jsonrpc.common.wrappers.SendMessageResponse;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.example.agents.Contracts.*;
import static com.example.agents.TestSupport.*;

class GatewayBoundaryTest {
    HttpServer server; String base;
    AtomicBoolean badEndpoint=new AtomicBoolean(), wrongRun=new AtomicBoolean();
    AtomicInteger dispatches=new AtomicInteger();
    AtomicReference<WorkOrder> received=new AtomicReference<>();
    AtomicReference<String> traceparent=new AtomicReference<>();
    @BeforeEach void start()throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        base="http://127.0.0.1:"+server.getAddress().getPort();
        server.createContext("/.well-known/agent-card.json",exchange->{
            String card=A2aJson.toJson(AgentCard.builder().name("test").description("test").version("1")
                    .supportedInterfaces(List.of(new AgentInterface("JSONRPC",badEndpoint.get()?base+"/untrusted":base+"/a2a")))
                    .capabilities(AgentCapabilities.builder().build()).defaultInputModes(List.of("application/json"))
                    .defaultOutputModes(List.of("application/json")).skills(List.of(AgentSkill.builder().id("DELIVERY").name("delivery").description("test").tags(List.of()).build())).build());
            byte[] body=card.getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
        });
        server.createContext("/a2a",exchange->{
            dispatches.incrementAndGet(); traceparent.set(exchange.getRequestHeaders().getFirst("traceparent"));
            var root=Json.MAPPER.readTree(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            var params=A2aJson.fromJson(root.get("params").toString(),MessageSendParams.class);
            WorkOrder input=Json.convert(((DataPart)params.message().parts().get(0)).data(),WorkOrder.class);received.set(input);
            Task task=Task.builder().id("remote-task").contextId("remote-context").status(new TaskStatus(TaskState.TASK_STATE_COMPLETED))
                    .metadata(Map.of("runId",wrongRun.get()?UUID.randomUUID().toString():input.runId()))
                    .artifacts(List.of(Artifact.builder().artifactId("finding").parts(new DataPart(Json.map(finding(Skill.DELIVERY,"IN_TRANSIT")))).build())).build();
            byte[] body=A2aJson.toJson(new SendMessageResponse(root.get("id").asString(),task)).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
        });
        server.start();
    }
    @AfterEach void stop(){server.stop(0);}
    A2aGateway gateway(){return new A2aGateway(new LabProperties("coordinator","demo",base,base,base,3000,800,20,500,true,"http://127.0.0.1:11434","unused"));}
    @Test void unexpectedCardUrlIsRejectedBeforeDispatch() {
        badEndpoint.set(true);
        assertEquals(Outcome.INVALID_RESULT,gateway().investigate(work(Skill.DELIVERY,"ORD-1001"),()->false,(e,d)->{}).outcome());
        assertEquals(0,dispatches.get());
    }
    @Test void remoteTaskFromAnotherRunCannotBeAggregated() {
        wrongRun.set(true);
        assertEquals(Outcome.INVALID_RESULT,gateway().investigate(work(Skill.DELIVERY,"ORD-1001"),()->false,(e,d)->{}).outcome());
    }
    @Test void actualWirePayloadContainsOnlyProjectedContextAndPropagatedTrace() {
        var input=work(Skill.DELIVERY,"ORD-1001");
        assertEquals(Outcome.SUCCESS,gateway().investigate(input,()->false,(e,d)->{}).outcome());
        assertEquals(input.facts().keySet(),received.get().facts().keySet());
        assertFalse(Json.write(received.get()).contains("SYNTHETIC_PRIVATE"));
        assertTrue(traceparent.get().startsWith("00-"+input.runId().replace("-","")+"-"));
    }
}
