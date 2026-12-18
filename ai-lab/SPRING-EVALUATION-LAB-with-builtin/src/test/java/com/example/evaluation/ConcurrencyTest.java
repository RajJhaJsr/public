package com.example.evaluation;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static com.example.evaluation.JsonSupport.JSON;
import static org.assertj.core.api.Assertions.*;

class ConcurrencyTest {
    @Test void saturatedControllerRejectsExtraWorkAndReleasesSlot() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var data = new GoldenDataset();
        var good = data.get("good");
        var evidence = new EvidenceFactory();
        var original = TestModels.demoProperties();
        var properties = new LabProperties("demo", original.generator(), original.judge(), 1, 1);
        var generator = new ReplyGenerator(prompt -> {
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("test timed out");
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            return TestModels.response(good.draft());
        }, evidence);
        var model = new DemoFixtureModel(data, false);
        var pipeline = new EvaluationPipeline(new DeterministicValidator(), new BuiltInChecks(model, evidence),
                new CustomRubricJudge(model, evidence), properties);
        var controller = new LabController(generator, pipeline, data,
                new GoldenEvaluationRunner(data, pipeline, properties), properties);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var first = executor.submit(() -> controller.generate(good.task()));
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> controller.lesson("good"))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(429));
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).decision()).isEqualTo(Contracts.Decision.PASS);
            assertThat(controller.lesson("good").decision()).isEqualTo(Contracts.Decision.PASS);
        } finally { release.countDown(); executor.shutdownNow(); }
    }
}
