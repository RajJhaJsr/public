package com.example.evaluation.ops;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import java.util.*;
import static com.example.evaluation.JsonSupport.JSON;
import static com.example.evaluation.ops.OpsContracts.*;

/** Promptfoo uses its built-in HTTP provider and webhook assertions; all application logic is Java. */
@RestController
@RequestMapping("/api/promptfoo")
public class PromptfooController {
    public record Column(@NotBlank @Pattern(regexp="[a-zA-Z0-9_-]{1,100}") String runId,
                         @Valid @NotNull Variant variant,
                         @NotBlank @Pattern(regexp="DEMO_SCRIPTED|OLLAMA_LIVE") String requireMode) {}
    public record ProviderRequest(@Valid @NotNull Column prompt,
                                  @NotBlank @Pattern(regexp="[a-zA-Z0-9_-]{1,80}") String caseId,
                                  @NotBlank @Pattern(regexp="[a-zA-Z0-9_-]{1,80}") String datasetVersion,
                                  @NotBlank @Pattern(regexp="[a-f0-9]{64}") String datasetSha256) {}
    public record Receipt(ProviderRequest request, CaseRun result) {}
    public record AssertionRequest(@NotNull String output, @NotNull JsonNode context) {}
    public record Verdict(boolean pass, double score, String reason) {}
    private final EvaluationOperations operations;
    private final VersionedDatasets datasets;
    private final ArtifactStore store;
    public PromptfooController(EvaluationOperations operations, VersionedDatasets datasets, ArtifactStore store) {
        this.operations=operations; this.datasets=datasets; this.store=store;
    }
    private static String receiptId(String run, String caseId) { return ArtifactStore.hash(List.of(run,caseId)); }
    @PostMapping("/provider")
    public Map<String,Object> provide(@Valid @RequestBody ProviderRequest request) {
        var status = operations.status();
        if (!request.prompt().requireMode().equals(status.get("mode")))
            return Map.of("error", "Expected " + request.prompt().requireMode() + "; server is " + status.get("mode"));
        if (!datasets.get(request.datasetVersion()).sha256().equals(request.datasetSha256()))
            return Map.of("error", "Dataset fingerprint changed; export the dataset again");
        String id = receiptId(request.prompt().runId(), request.caseId());
        CaseRun result;
        if (store.exists("promptfoo-results", id)) {
            var previous = store.read("promptfoo-results", id, Receipt.class);
            if (!previous.request().equals(request)) return Map.of("error", "Run ID reused with different configuration");
            result = previous.result();
        } else {
            result = operations.singleCase(request.caseId(), new SingleCaseRequest(request.datasetVersion(), request.prompt().variant(), request.prompt().runId()));
            store.create("promptfoo-results", id, new Receipt(request, result));
        }
        if (result.error() != null || result.output() == null) return Map.of("error", "Case execution failed");
        var metadata = new LinkedHashMap<String,Object>();
        metadata.put("traceId",result.traceId()); metadata.put("caseId",result.caseId()); metadata.put("evaluation",result.evaluation());
        metadata.put("datasetSha256",request.datasetSha256()); metadata.put("mode",status.get("mode"));
        metadata.put("evaluatorFingerprint",status.get("evaluatorFingerprint")); metadata.put("release",status.get("release"));
        metadata.put("promptRef",request.prompt().variant().promptRef()); metadata.put("agentVersion",request.prompt().variant().agentVersion());
        metadata.put("runId",request.prompt().runId());
        var response = new LinkedHashMap<String,Object>(); response.put("output",result.output()); response.put("metadata",metadata);
        var usage=result.usage();
        if (usage != null && usage.inputTokens() != null && usage.outputTokens() != null)
            response.put("tokenUsage",Map.of("prompt",usage.inputTokens(),"completion",usage.outputTokens(),"total",usage.inputTokens()+usage.outputTokens()));
        if (usage != null && usage.estimatedCostUsd() != null) response.put("cost",usage.estimatedCostUsd());
        return response;
    }
    @PostMapping("/assertions/{dimension}")
    public Verdict grade(@PathVariable String dimension, @Valid @RequestBody AssertionRequest request) {
        try {
            JsonNode prompt = request.context().path("prompt");
            if (prompt.isObject() && prompt.has("raw")) prompt=prompt.path("raw");
            if (prompt.isString()) prompt=JSON.readTree(prompt.asString());
            var column=JSON.treeToValue(prompt, Column.class);
            String caseId=request.context().path("vars").path("caseId").asString();
            var receipt=store.read("promptfoo-results",receiptId(column.runId(),caseId),Receipt.class);
            var vars=request.context().path("vars");
            if (!column.equals(receipt.request().prompt()) || !receipt.request().datasetSha256().equals(vars.path("datasetSha256").asString())
                    || !receipt.request().datasetVersion().equals(vars.path("datasetVersion").asString())
                    || !request.output().equals(receipt.result().output())) return verdict(false,"Output or dataset does not match this execution receipt");
            if (dimension.equals("supportPath")) return verdict(request.output().contains("/support/orders"),"Reply must offer /support/orders");
            if (!com.example.evaluation.tools.QualityGate.REQUIRED.contains(dimension)) return verdict(false,"Unknown evaluation dimension");
            var report=receipt.result().evaluation(); var check=report == null ? null : report.checks().get(dimension);
            if (check == null || !Set.of(com.example.evaluation.Contracts.Status.PASS,com.example.evaluation.Contracts.Status.FAIL).contains(check.status()))
                return verdict(false,dimension + ": incomplete evaluation");
            return verdict(check.status() == com.example.evaluation.Contracts.Status.PASS,dimension + ": " + check.status() + ". " + check.detail());
        } catch (RuntimeException e) { return verdict(false,"Missing or invalid execution receipt"); }
    }
    private static Verdict verdict(boolean passed,String reason) { return new Verdict(passed,passed ? 1 : 0,reason); }
}
