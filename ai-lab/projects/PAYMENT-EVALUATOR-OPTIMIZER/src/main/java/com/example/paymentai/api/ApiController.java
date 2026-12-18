package com.example.paymentai.api;

import com.example.paymentai.persistence.ExecutionStore;
import com.example.paymentai.service.ExecutionWorker;
import com.example.paymentai.evaluation.GoldenEvaluationService;
import com.example.paymentai.evaluation.SpringAiBaselineEvaluators;
import org.springframework.beans.factory.ObjectProvider;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

@RestController
@RequestMapping("/api/v1")
public class ApiController {
    private final ExecutionStore store;
    private final ExecutionWorker worker;
    private final String reviewerToken;
    private final GoldenEvaluationService golden;
    private final ObjectProvider<SpringAiBaselineEvaluators> builtin;
    public ApiController(ExecutionStore store, ExecutionWorker worker, GoldenEvaluationService golden,
            ObjectProvider<SpringAiBaselineEvaluators> builtin,
            @Value("${app.review-token}") String reviewerToken) {
        this.store=store;this.worker=worker;this.golden=golden;this.builtin=builtin;this.reviewerToken=reviewerToken;
    }
    public record Submit(String paymentId,String question,boolean async) {}
    public record ReviewDecision(String decision,String reviewerId,String note,String correctedAnswer) {}
    public record Feedback(String label,String comments) {}
    public record BuiltinEvaluation(String question,String evidenceJson,String answer,String materialClaim) {}
    private String principal(String principal) {
        // DEMO ONLY! Replace with OAuth2/JWT identity from SecurityContext in production.
        if (principal==null || principal.isBlank()) throw new SecurityException("X-Demo-Principal header required");
        return principal;
    }
    private ExecutionStore.Run owned(String id,String principal) {
        ExecutionStore.Run run = store.get(id).orElseThrow(() -> new NoSuchElementException("Execution not found"));
        if (!run.principalId().equals(principal(principal))) throw new SecurityException("Not authorized");
        return run;
    }
    private void reviewer(String token) {
        if (token==null || token.isBlank() || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
              reviewerToken.getBytes(StandardCharsets.UTF_8))) throw new SecurityException("Reviewer credential required");
    }
    @PostMapping("/responses")
    public ResponseEntity<?> create(@RequestHeader("X-Demo-Principal") String principal,
            @RequestHeader("Idempotency-Key") String key,@RequestBody Submit payload) {
        String id=store.submit(payload.paymentId(),principal(principal),payload.question(),key);
        if (!payload.async()) worker.process(id);
        return ResponseEntity.status(payload.async()?202:200).body(store.get(id).orElseThrow());
    }
    @GetMapping("/responses/{id}")
    public ExecutionStore.Run status(@PathVariable String id,@RequestHeader("X-Demo-Principal") String principal) {
        return owned(id,principal);
    }
    @GetMapping("/responses/{id}/events")
    public List<ExecutionStore.Event> events(@PathVariable String id,@RequestHeader("X-Demo-Principal") String principal) {
        owned(id,principal); return store.events(id);
    }
    @GetMapping("/responses/{id}/review")
    public ExecutionStore.Review review(@PathVariable String id,@RequestHeader("X-Demo-Principal") String principal) {
        owned(id,principal); return store.review(id).orElseThrow(() -> new NoSuchElementException("No review case"));
    }
    @PostMapping("/reviews/{executionId}/decision")
    public Map<String,Object> decide(@PathVariable String executionId,
            @RequestHeader("X-Reviewer-Token") String token,@RequestBody ReviewDecision decision) {
        reviewer(token);
        if (decision.reviewerId()==null || decision.reviewerId().isBlank()) throw new IllegalArgumentException("Reviewer id required");
        boolean applied=store.reviewDecision(executionId,decision.reviewerId(),decision.decision(),decision.note(),decision.correctedAnswer());
        return Map.of("applied",applied,"executionId",executionId);
    }
    @PostMapping("/evaluations/builtin")
    public Map<String,Boolean> runBuiltin(@RequestHeader("X-Reviewer-Token") String token,
            @RequestBody BuiltinEvaluation request) {
        reviewer(token);
        var service = builtin.getIfAvailable();
        if (service == null) throw new IllegalStateException("Built-in model evaluators require app.mode=local");
        return service.compare(request.question(),request.evidenceJson(),request.answer(),request.materialClaim());
    }
    @PostMapping("/evaluations/golden")
    public GoldenEvaluationService.Report runGolden(@RequestHeader("X-Reviewer-Token") String token) throws IOException {
        reviewer(token); return golden.evaluate();
    }
    @PostMapping("/responses/{id}/feedback")
    public Map<String,Object> feedback(@PathVariable String id,@RequestHeader("X-Reviewer-Token") String token,
            @RequestBody Feedback data) {
        reviewer(token); store.get(id).orElseThrow(); store.feedback(id,data.label(),data.comments());
        return Map.of("recorded",true);
    }
}
