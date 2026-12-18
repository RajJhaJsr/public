package com.example.evaluation;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import static com.example.evaluation.Contracts.*;

@RestController
@RequestMapping("/api")
public class LabController {
    private final ReplyGenerator generator;
    private final EvaluationPipeline pipeline;
    private final GoldenDataset dataset;
    private final GoldenEvaluationRunner golden;
    private final LabProperties properties;
    private final Semaphore slots;

    public LabController(ReplyGenerator generator, EvaluationPipeline pipeline, GoldenDataset dataset,
                         GoldenEvaluationRunner golden, LabProperties properties) {
        this.generator = generator;
        this.pipeline = pipeline;
        this.dataset = dataset;
        this.golden = golden;
        this.properties = properties;
        this.slots = new Semaphore(properties.maxConcurrentRuns());
    }

    @GetMapping("/info")
    Map<String, Object> info() {
        return Map.of("mode", properties.demo() ? "DEMO_SCRIPTED" : "OLLAMA_LIVE",
                "purpose", "Non-RAG evaluation learning lab; drafts only, no customer messages sent",
                "demoNote", "Scripted mode supports only bundled task/answer combinations",
                "springAi", "2.0.2", "expertValidated", false);
    }

    @GetMapping("/examples")
    List<GoldenCase> examples() { return dataset.cases(); }

    @PostMapping("/replies")
    EvaluationReport generate(@Valid @RequestBody SupportTask task) {
        return bounded(() -> {
            String draft;
            try { draft = generator.generate(task); }
            catch (RuntimeException ex) {
                // A generation failure never produces a successful reply or a synthetic passing answer.
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Generation unavailable or unsupported demo task");
            }
            return pipeline.evaluate(task, draft);
        });
    }

    @PostMapping("/evaluate")
    EvaluationReport evaluate(@Valid @RequestBody EvaluateRequest request) {
        return bounded(() -> pipeline.evaluate(request.task(), request.draft()));
    }

    @PostMapping("/lessons/{id}")
    EvaluationReport lesson(@PathVariable String id) {
        GoldenCase example;
        try { example = dataset.get(id); }
        catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.NOT_FOUND); }
        return bounded(() -> pipeline.evaluate(example.task(), example.draft()));
    }

    @PostMapping("/golden")
    GoldenReport golden() { return bounded(golden::run); }

    private <T> T bounded(Supplier<T> work) {
        // Prevent an accidental unbounded queue of expensive local-model requests.
        if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        try { return work.get(); }
        finally { slots.release(); }
    }
}
