package com.example.agents;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static com.example.agents.Contracts.*;
import static com.example.agents.TestSupport.*;

/** Real Spring AI ChatClient + Ollama HTTP adapter, against a stub. NOT model quality evaluation. */
class OllamaContractTest {
    HttpServer server;
    AtomicReference<String> requestBody=new AtomicReference<>();
    AtomicReference<String> answer=new AtomicReference<>("{\"delegates\":[\"DELIVERY\",\"REFUND\"],\"reason\":\"Independent checks\"}");
    Reasoner reasoner;
    @BeforeEach void setup() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/chat", exchange->{
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            byte[] body=Json.write(Map.of("model","lab-model","message",Map.of("role","assistant","content",answer.get()),
                    "done",true,"prompt_eval_count",100,"eval_count",40)).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);
            exchange.getResponseBody().write(body);exchange.close();
        });
        server.start();
        var p=new LabProperties("coordinator","ollama","http://127.0.0.1:8080","http://127.0.0.1:8081","http://127.0.0.1:8082",60000,800,20,500,false,
                "http://127.0.0.1:"+server.getAddress().getPort(),"lab-model");
        reasoner=new LabConfiguration().reasoner(p);
    }
    @AfterEach void close(){server.stop(0);}
    @Test void providerReceivesModelAndBoundedTokenOptions() {
        Plan plan=reasoner.plan(Objective.DELIVERY_AND_REFUND,"Where is my order?");
        assertEquals(2,plan.delegates().size());
        var body=Json.MAPPER.readTree(requestBody.get());
        assertEquals("lab-model",body.path("model").asString());
        assertEquals(400,body.path("options").path("num_predict").asInt());
        assertEquals(4096,body.path("options").path("num_ctx").asInt());
    }
    @Test void unknownPlannerFieldsAreRejected() {
        answer.set("{\"delegates\":[\"DELIVERY\"],\"reason\":\"x\",\"url\":\"http://evil.invalid\"}");
        assertThrows(RuntimeException.class,()->reasoner.plan(Objective.DELIVERY_ONLY,"x"));
    }
    @Test void specialistPromptReceivesOnlyScopedFactsAndEvidence() {
        answer.set("A short draft note.");var finding=finding(Skill.DELIVERY,"IN_TRANSIT");
        assertEquals("A short draft note.",reasoner.explain(Skill.DELIVERY,finding.facts(),finding.evidence()));
        assertTrue(requestBody.get().contains("shipment:TRK-1"));
        assertFalse(requestBody.get().contains("paidMinor"));assertFalse(requestBody.get().contains("privateNotes"));
        assertEquals("OLLAMA_DRAFT_UNVERIFIED",reasoner.mode());
    }
    @Test void tooLongModelNoteIsRejected() {
        answer.set("x".repeat(2001));
        assertThrows(IllegalStateException.class,()->reasoner.explain(Skill.DELIVERY,Map.of(),List.of()));
    }
}
