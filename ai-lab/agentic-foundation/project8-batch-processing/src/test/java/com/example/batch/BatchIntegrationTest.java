package com.example.batch;

import com.example.batch.core.*;

import static com.example.batch.core.Domain.*;
import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;

class BatchIntegrationTest {
    @Test
    void coreChecks() throws Exception {
        CoreChecks.main(new String[0]);
    }

    @Test
    void springChatClientUsesSystemAndUser() {
        assertEquals("22.00", new SpringPromptModel().apply(Fixtures.REFINED, "Subtotal: 20.00; Grand total: 22.00"));
    }

    @Test
    void springPromptExperiment() {
        assertEquals(Fixtures.REFINED, Planning.selectPrompt(Fixtures.calibration(), new SpringPromptModel()));
    }

    @Test
    void stubBatchWithSpringAi() throws Exception {
        var c = new StubBatchModelClient(new SpringPromptModel());
        var s = c.submit(Fixtures.liveSample());
        BatchWorkflow.await(c, s.id(), 3, Duration.ZERO);
        assertTrue(c.getResults(s.id()).stream().allMatch(r -> r.outcome() == Outcome.SUCCEEDED));
    }

    @Test
    void allStages() throws Exception {
        var lab = new BatchLab(new SpringPromptModel());
        for (int i = 1; i <= 11; i++) lab.stage(i);
    }

    @Test
    void parseProviderStatus() {
        var client = new AnthropicBatchModelClient("dummy", "dummy");
        var node = JsonMapper.builder().build().readTree("""
                {"id":"msgbatch_example","processing_status":"ended","request_counts":{"processing":0,"succeeded":2,"errored":1,"canceled":0,"expired":1}}
                """);
        assertEquals(4, client.parseStatus(node).counts().total());
    }

    @Test
    void parseProviderSuccess() {
        var client = new AnthropicBatchModelClient("dummy", "dummy");
        var node = JsonMapper.builder().build().readTree("""
                {"custom_id":"a","result":{"type":"succeeded","message":{"content":[{"type":"text","text":"12.50"}],"usage":{"input_tokens":12,"output_tokens":3}}}}
                """);
        var r = client.parseResult(node);
        assertEquals("12.50", r.text());
        assertEquals(12, r.usage().inputTokens());
    }

    @Test
    void parseProviderErrors() {
        var client = new AnthropicBatchModelClient("dummy", "dummy");
        var node = JsonMapper.builder().build().readTree("""
                {"custom_id":"a","result":{"type":"errored","error":{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}}}
                """);
        assertEquals(ErrorKind.TRANSIENT, client.parseResult(node).errorKind());
        assertEquals(ErrorKind.CONTEXT_LIMIT, AnthropicBatchModelClient.classify("invalid_request_error", "prompt is too long"));
    }
}
