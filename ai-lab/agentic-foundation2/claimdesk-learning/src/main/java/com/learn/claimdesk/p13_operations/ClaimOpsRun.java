package com.learn.claimdesk.p13_operations;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.io.ClassPathResource;

import com.learn.claimdesk.core.Domain.Claim;
import com.learn.claimdesk.core.Fixtures;
import com.learn.claimdesk.p04_guardrails.AuditLog;
import com.learn.claimdesk.p04_guardrails.Escalation;
import com.learn.claimdesk.p04_guardrails.PayoutDeskTools;
import com.learn.claimdesk.p10_multiagent.InvestigationTools;
import com.learn.claimdesk.p13_operations.ModelTierRouter.Task;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

/**
 * The online workload: one claim through four agents, the way ClaimDesk runs it all day.
 * <pre>
 *   claimdesk.run (claim)
 *     triage   (cheap model)  -> LOW / HIGH
 *     coverage (tools)  \  in parallel, on virtual threads
 *     history  (tools)  /
 *     assessor (model picked by the triage result)
 * </pre>
 * Every agent's ChatClient is built with the ObservationRegistry, so Spring AI records the client call, each
 * advisor, each tool and each model call under the agent's observation.
 */
public class ClaimOpsRun {

    /** stableFirst = false is the caching ANTI-PATTERN: per-claim text at the top of the system prompt. */
    public record Config(boolean tiering, boolean stableFirst, Double budgetUsd) {
        public static final Config DEFAULT = new Config(true, true, null);
    }

    public enum Status { DONE, STOPPED_OVER_BUDGET }

    public record AgentResult(String agent, String model, String text, String stoppedBy) {
        public boolean stopped() {
            return stoppedBy != null;
        }
    }

    public record Outcome(String claimId, Status status, List<AgentResult> results, double costUsd) {}

    static final String TRIAGE = "ROLE: triage\nClassify the claim. Reply: COMPLEXITY: <LOW|HIGH> - <short reason>.";
    static final String HISTORY = "ROLE: history\nLook up the policyholder's earlier claims and payouts. Reply in one line.";
    static final String COVERAGE = "ROLE: coverage\nCheck the claim is covered and what is payable. Use check_coverage.";
    static final String ASSESSOR = "ROLE: assessor\nRecommend the next step for the claim from the findings. One line.";
    static final String WORDING = load("fixtures/policy-wording-home-2025-v2.txt");

    private final ChatModel model;
    private final ObservationRegistry registry;
    private final CostMeter meter;
    private final Config config;
    private final ModelTierRouter router;
    private final List<ToolCallback> coverageTools = only(ToolCallbacks.from(new PayoutDeskTools(new Escalation(new AuditLog()))), "check_coverage");
    private final List<ToolCallback> historyTools = only(ToolCallbacks.from(new InvestigationTools()), "list_prior_claims", "list_payouts");

    public ClaimOpsRun(ChatModel model, ObservationRegistry registry, CostMeter meter, Config config) {
        this.model = model;
        this.registry = registry;
        this.meter = meter;
        this.config = config;
        this.router = new ModelTierRouter(config.tiering());
    }

    public Outcome process(String claimId) {
        Claim claim = Fixtures.claims().stream().filter(c -> c.claimId().equals(claimId)).findFirst().orElseThrow();
        String facts = "Claim %s (%s) for policyholder %s: amount %s, status %s. %s".formatted(claim.claimId(), claim.type(),
                claim.policyholderId(), claim.claimedAmount().toPlainString(), claim.status(), claim.description());
        List<AgentResult> results = new ArrayList<>();
        Observation run = Observation.createNotStarted("claimdesk.run", registry)
                .highCardinalityKeyValue("claim", claimId).start(); // claim id: high cardinality, trace only
        try (Observation.Scope scope = run.openScope()) {
            AgentResult triage = agent(run, claimId, "triage", Task.TRIAGE, TRIAGE, facts, List.of());
            results.add(triage);
            if (!triage.stopped()) {
                try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                    Future<AgentResult> coverage = pool.submit(() -> agent(run, claimId, "coverage", Task.COVERAGE,
                            withWording(COVERAGE, claim), facts, coverageTools));
                    Future<AgentResult> history = pool.submit(() -> agent(run, claimId, "history", Task.LOOKUP, HISTORY,
                            facts, historyTools));
                    results.add(coverage.get());
                    results.add(history.get());
                }
                catch (InterruptedException | ExecutionException e) {
                    throw new IllegalStateException("agent failed", e);
                }
            }
            if (results.stream().noneMatch(AgentResult::stopped)) {
                String findings = facts + "\nFindings:\n- " + triage.text() + "\n- " + results.get(1).text() + "\n- " + results.get(2).text();
                results.add(agent(run, claimId, "assessor", ModelTierRouter.assessTask(triage.text()),
                        withWording(ASSESSOR, claim), findings, List.of()));
            }
        }
        finally {
            run.stop();
        }
        Status status = results.stream().anyMatch(AgentResult::stopped) ? Status.STOPPED_OVER_BUDGET : Status.DONE;
        return new Outcome(claimId, status, results, meter.spentOn(claimId));
    }

    private AgentResult agent(Observation run, String claimId, String name, Task task, String system, String user,
            List<ToolCallback> tools) {
        String modelName = router.modelFor(task);
        // A virtual thread starts with NO current observation; without parentObservation(run) this agent would
        // start a separate trace and the run would fall apart into pieces.
        return Observation.createNotStarted("claimdesk.agent", registry).lowCardinalityKeyValue("agent", name)
                .parentObservation(run).observe(() -> {
                    List<Advisor> advisors = config.budgetUsd() == null ? List.of()
                            : List.of(new CostMeter.BudgetGuard(meter, claimId, config.budgetUsd()));
                    ChatClient client = ChatClient.builder(model, registry, null, null).defaultAdvisors(advisors).build();
                    try {
                        var request = client.prompt().system(system).user(user)
                                .options(ChatOptions.builder().model(modelName).maxTokens(100)); // one-line replies: max_tokens sized to the task
                        if (!tools.isEmpty()) request = request.toolCallbacks(tools);
                        return new AgentResult(name, modelName, request.call().content(), null);
                    }
                    catch (CostMeter.BudgetExceededException e) {
                        System.out.println("  [budget] " + name + " not run: " + e.getMessage());
                        return new AgentResult(name, modelName, null, e.getMessage());
                    }
                });
    }

    /** Stable parts first (role + policy wording), so every claim shares one cacheable prefix. */
    private String withWording(String role, Claim claim) {
        String stable = role + "\n\nPOLICY WORDING\n" + WORDING;
        return config.stableFirst() ? stable : "Claim under review: " + claim.claimId() + " (" + claim.status() + ")\n" + stable;
    }

    private static List<ToolCallback> only(ToolCallback[] tools, String... names) {
        Set<String> wanted = Set.of(names);
        return List.of(tools).stream().filter(t -> wanted.contains(t.getToolDefinition().name())).toList();
    }

    private static String load(String path) {
        try {
            return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
