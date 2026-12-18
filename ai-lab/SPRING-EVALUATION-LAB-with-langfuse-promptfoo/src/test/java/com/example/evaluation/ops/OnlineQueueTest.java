package com.example.evaluation.ops;

import com.example.evaluation.*;
import com.example.evaluation.Contracts.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ChatModel;
import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.example.evaluation.ops.OpsContracts.*;
import static org.assertj.core.api.Assertions.*;

class OnlineQueueTest {
    @TempDir Path directory;
    @Test void queueSaturationIsVisibleAndNeverBecomesAPass() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var fixture = fixture(1, entered, release, new AtomicInteger())) {
            var request = new TrafficRequest(fixture.golden.get("good").task(), new Variant(null, null, null));
            var first = fixture.operations.traffic(request);
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            var second = fixture.operations.traffic(request);
            var third = fixture.operations.traffic(request);
            assertThat(first.evaluationStatus()).isEqualTo("QUEUED");
            assertThat(second.evaluationStatus()).isEqualTo("QUEUED");
            assertThat(third.evaluationStatus()).isEqualTo("QUEUE_FULL");
            assertThat(third.evaluation()).isNull();
            release.countDown();
            for (int i=0; i<100 && !fixture.operations.trace(second.id()).trace().evaluationStatus().equals("COMPLETED"); i++) Thread.sleep(20);
            assertThat(fixture.operations.trace(second.id()).trace().evaluation().decision()).isEqualTo(Decision.PASS);
        } finally { release.countDown(); }
    }
    @Test void zeroSamplingMakesNoJudgeCalls() throws Exception {
        var calls = new AtomicInteger();
        try (var f = fixture(0, new CountDownLatch(0), new CountDownLatch(0), calls)) {
            var trace = f.operations.traffic(new TrafficRequest(f.golden.get("good").task(), new Variant(null,null,null)));
            assertThat(trace.evaluationStatus()).isEqualTo("NOT_SAMPLED");
            assertThat(trace.evaluation()).isNull();
            assertThat(calls).hasValue(0);
        }
    }
    @Test void restartMarksLostInMemoryWorkAsInterrupted() throws Exception {
        try (var f = fixture(0, new CountDownLatch(0), new CountDownLatch(0), new AtomicInteger())) {
            var task = f.golden.get("good").task();
            var saved = new TraceRecord("a".repeat(32), "b".repeat(16), "2026-11-05T00:00:00Z", "DEMO_SCRIPTED", "production",
                    new Variant(null,null,null), null, task, "reply", "QUEUED", null, null, 1);
            f.store.create("traces", saved.id(), saved);
            try (var restarted = fixture(0, new CountDownLatch(0), new CountDownLatch(0), new AtomicInteger())) {
                assertThat(restarted.operations.trace(saved.id()).trace().evaluationStatus()).isEqualTo("INTERRUPTED");
                assertThat(restarted.operations.trace(saved.id()).trace().evaluation()).isNull();
            }
        }
    }
    Fixture fixture(double sample, CountDownLatch entered, CountDownLatch release, AtomicInteger calls) throws Exception {
        var properties = new OpsProperties(directory.toString(), "test", sample, 1,
                new OpsProperties.Langfuse(false,"http://localhost:3000","","","order-support",60,false),
                new OpsProperties.Pricing(-1,-1),new OpsProperties.Pricing(-1,-1));
        var lab = new LabProperties("demo",new LabProperties.ModelSettings("http://localhost:11434","generator"),
                new LabProperties.ModelSettings("http://localhost:11434","judge"),1,2);
        var golden = new GoldenDataset(); var store = new ArtifactStore(properties); var gateway = new LangfuseGateway(properties,store);
        var datasets = new VersionedDatasets(store,golden); var telemetry = new LabTelemetry(store,properties,lab,gateway);
        var evidence = new EvidenceFactory(); var delegate = new DemoFixtureModel(golden,false);
        ChatModel judge = prompt -> {
            calls.incrementAndGet(); entered.countDown();
            try { if (!release.await(3,TimeUnit.SECONDS)) throw new IllegalStateException("test timeout"); }
            catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            return delegate.call(prompt);
        };
        var pipeline = new EvaluationPipeline(new DeterministicValidator(),new BuiltInChecks(judge,evidence),new CustomRubricJudge(judge,evidence),lab);
        var operations = new EvaluationOperations(store,datasets,new PromptCatalog(gateway,properties),
                new VariantExecutor(lab,golden,evidence,telemetry),pipeline,telemetry,gateway,lab,properties);
        return new Fixture(operations,telemetry,store,golden);
    }
    record Fixture(EvaluationOperations operations, LabTelemetry telemetry, ArtifactStore store, GoldenDataset golden) implements AutoCloseable {
        public void close() { operations.shutdown(); telemetry.close(); }
    }
}
