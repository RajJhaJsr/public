package com.example.agents;

import org.junit.jupiter.api.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.a2aproject.sdk.client.*;
import org.a2aproject.sdk.client.config.ClientConfig;
import org.a2aproject.sdk.client.transport.jsonrpc.*;
import org.a2aproject.sdk.jsonrpc.common.json.JsonUtil;
import org.a2aproject.sdk.spec.*;
import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static com.example.agents.Contracts.*;
import static com.example.agents.TestSupport.*;

/** Real HTTP + official SDK Client, independent of the lab's A2aGateway. */
class SdkInteroperabilityTest {
    static ConfigurableApplicationContext app;
    static String base;
    static final HttpClient http=HttpClient.newHttpClient();
    @BeforeAll static void startServer() throws Exception {
        int port;try(var socket=new java.net.ServerSocket(0)){port=socket.getLocalPort();}
        base="http://127.0.0.1:"+port;
        app=new SpringApplicationBuilder(LabApplication.class).run("--server.port="+port,"--lab.role=delivery","--lab.public-url="+base,
                "--logging.level.root=WARN");
    }
    @AfterAll static void stopServer(){if(app!=null)app.close();}
    static String raw(String body,String version)throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base+"/a2a")).header("Content-Type","application/json")
                .header("A2A-Version",version).POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString()).body();
    }
    static AgentCard card()throws Exception {
        return JsonUtil.fromJson(http.send(HttpRequest.newBuilder(URI.create(base+"/.well-known/agent-card.json")).GET().build(),
                HttpResponse.BodyHandlers.ofString()).body(),AgentCard.class);
    }
    static Client client(AtomicReference<Task> result)throws Exception {
        return Client.builder(card()).clientConfig(ClientConfig.builder().setStreaming(false).setPolling(true)
                .setAcceptedOutputModes(List.of("application/json")).build())
                .withTransport(JSONRPCTransport.class,new JSONRPCTransportConfig())
                .addConsumers(List.of((event,c)->{if(event instanceof TaskEvent task)result.set(task.getTask());})).build();
    }
    @Test void discoveryAdvertisesOneSupportedSkillAndNoStreaming()throws Exception {
        var c=card();assertEquals("1.0",c.supportedInterfaces().get(0).protocolVersion());
        assertFalse(c.capabilities().streaming());assertFalse(c.capabilities().pushNotifications());
        assertEquals("DELIVERY",c.skills().get(0).id());
    }
    @Test void officialSdkCanSendPollAndReadStructuredArtifact()throws Exception {
        var result=new AtomicReference<Task>();
        try(var client=client(result)) {
            client.sendMessage(params(work(Skill.DELIVERY,"ORD-1001")).message());
            assertNotNull(result.get());String id=result.get().id();
            Task task=result.get();long end=System.currentTimeMillis()+5000;
            while(!task.status().state().isFinal()&&System.currentTimeMillis()<end){Thread.sleep(20);task=client.getTask(new TaskQueryParams(id,0));}
            assertEquals(TaskState.TASK_STATE_COMPLETED,task.status().state());
            assertInstanceOf(DataPart.class,task.artifacts().get(0).parts().get(0));
        }
    }
    @Test void officialSdkCanCancelSlowTask()throws Exception {
        var result=new AtomicReference<Task>();
        try(var client=client(result)) {
            client.sendMessage(params(work(Skill.DELIVERY,"ORD-1002")).message());
            Task canceled=client.cancelTask(new CancelTaskParams(result.get().id()));
            assertEquals(TaskState.TASK_STATE_CANCELED,canceled.status().state());
        }
    }
    @Test void unknownMethodReturnsJsonRpcError()throws Exception {
        assertTrue(raw("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"wrong\",\"params\":{}}","1.0").contains("-32601"));
    }
    @Test void wrongProtocolVersionIsRejected()throws Exception {
        assertTrue(raw("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"GetTask\",\"params\":{\"id\":\"x\"}}","0.3").contains("-32009"));
    }
    @Test void malformedJsonDoesNotBecomeAnInternalServerError()throws Exception {
        String result=raw("{not-json","1.0");
        assertTrue(result.contains("-32700")); assertTrue(result.contains("\"id\":null"));
    }
    @Test void unsupportedStreamingReturnsExplicitError()throws Exception {
        assertTrue(raw("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"SendStreamingMessage\",\"params\":{}}","1.0").contains("-32004"));
    }
    @Test void realGatewayUsesTheSameWireProtocol()throws Exception {
        var p=new LabProperties("coordinator","demo",base,base,base,3000,800,20,500,true,"http://127.0.0.1:11434","unused");
        var result=new A2aGateway(p).investigate(work(Skill.DELIVERY,"ORD-1001"),()->false,(e,d)->{});
        assertEquals(Outcome.SUCCESS,result.outcome(),result.detail());
    }
}
