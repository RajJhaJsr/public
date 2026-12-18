package com.example.raglab;
import com.example.raglab.Knowledge.RetrievalMode;
import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import static org.assertj.core.api.Assertions.*;

/** Real Spring AI adapters against a local HTTP fixture. Synthetic vectors/answer; no model weights. */
@SpringBootTest @ActiveProfiles("ollama")
class OllamaTransportIntegrationTest {
    private static final List<String> embeddingRequests=new CopyOnWriteArrayList<>();
    private static final List<String> chatRequests=new CopyOnWriteArrayList<>();
    private static final HttpServer server=startServer();
    @Autowired private RetrievalService retrieval;
    @Autowired private RagService rag;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.ollama.base-url",()->"http://127.0.0.1:"+server.getAddress().getPort());
        registry.add("spring.ai.ollama.init.pull-model-strategy",()->"never");
    }
    @AfterAll static void stop(){server.stop(0);}
    @Test void realSpringAiEmbeddingAdapterUsesConfiguredModelPrefixesAndNoTruncation() {
        var r=retrieval.retrieve("client callback verification",RetrievalMode.PARENT_CHILD,1);
        assertThat(r.searchMethod()).isEqualTo("OLLAMA_EMBEDDING_COSINE");
        assertThat(r.context()).contains("prohibits release");
        assertThat(embeddingRequests).allSatisfy(request->assertThat(JsonPath.<Map<String,Object>>read(request,"$"))
                .containsEntry("truncate",false).containsEntry("model","nomic-embed-text"));
        assertThat(embeddingRequests).anyMatch(request->request.contains("search_document: "));
        assertThat(embeddingRequests).anyMatch(request->request.contains("search_query: client callback verification"));
    }
    @Test void realChatClientSendsRetrievedEvidenceToOllamaProtocolAndReturnsCitedAnswer() {
        var answer=rag.ask("client callback verification",RetrievalMode.PARENT_CHILD,1);
        assertThat(answer.answer()).contains("[S1]"); assertThat(answer.citationIdsValid()).isTrue();
        assertThat(chatRequests).anySatisfy(request->{
            assertThat(request).contains("prohibits release","llama3.2:3b");
            assertThat(JsonPath.<Boolean>read(request,"$.stream")).isFalse();
            assertThat(JsonPath.<Integer>read(request,"$.options.num_ctx")).isEqualTo(16384);
        });
    }
    private static HttpServer startServer() {
        try {
            HttpServer fixture=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            fixture.createContext("/api/embed",exchange->{
                String request=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);
                embeddingRequests.add(request);
                Object raw=JsonPath.read(request,"$.input");
                List<?> inputs=raw instanceof List<?> list?list:List.of(raw);
                var vectors=inputs.stream().map(Object::toString).map(text->text.toLowerCase(Locale.ROOT).contains("client callback verification")
                        ?List.of(1.0,0.0,0.0):List.of(0.0,1.0,0.0)).toList();
                reply(exchange,Map.of("model","nomic-embed-text","embeddings",vectors,"total_duration",1,"load_duration",1,"prompt_eval_count",1));
            });
            fixture.createContext("/api/chat",exchange->{
                chatRequests.add(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
                reply(exchange,Map.of("model","llama3.2:3b","created_at","2026-10-29T00:00:00Z",
                        "message",Map.of("role","assistant","content","A confirmed negative-list match requires escalation. [S1]"),
                        "done",true,"done_reason","stop","total_duration",1,"eval_count",10,"prompt_eval_count",10));
            });
            fixture.createContext("/api/tags",exchange->reply(exchange,Map.of("models",List.of())));
            fixture.start(); return fixture;
        } catch(IOException e){throw new ExceptionInInitializerError(e);}
    }
    private static void reply(HttpExchange exchange,Object response) throws IOException {
        byte[] bytes=JsonMapper.builder().build().writeValueAsBytes(response);
        exchange.getResponseHeaders().set("Content-Type","application/json");
        exchange.sendResponseHeaders(200,bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
    }
}
