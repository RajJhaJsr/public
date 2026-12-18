package com.learn.claimdesk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.definition.ToolDefinition;

import com.learn.claimdesk.core.AgentTracer;
import com.learn.claimdesk.core.MockChatModel;
import com.learn.claimdesk.core.tools.ClaimTools;
import com.learn.claimdesk.p10_multiagent.AgentDefinition;
import com.learn.claimdesk.p10_multiagent.Agents;
import com.learn.claimdesk.p10_multiagent.Coordinator;
import com.learn.claimdesk.p10_multiagent.Handoffs;
import com.learn.claimdesk.p10_multiagent.Handoffs.Handoff;
import com.learn.claimdesk.p10_multiagent.Handoffs.Investigation;
import com.learn.claimdesk.p10_multiagent.Handoffs.Round;
import com.learn.claimdesk.p10_multiagent.Handoffs.SpawnRequest;
import com.learn.claimdesk.p10_multiagent.InvestigationTools;
import com.learn.claimdesk.p10_multiagent.P10Data;
import com.learn.claimdesk.p10_multiagent.P10Script;
import com.learn.claimdesk.p10_multiagent.SubagentRunner;
import com.learn.claimdesk.p10_multiagent.SubagentRunner.Run;

/**
 * P10 - Multi-agent orchestration. Run alone: mvn test -Dtest=P10*
 * Good breakpoints: SubagentRunner.run (the ONLY input a subagent gets: request.task()), Coordinator.investigate
 * (the hub's history between rounds), Coordinator.runAllAtOnce (parallel spawns), P10Script.synthesise (gap check).
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class P10MultiAgentTest {

    private static final String SIMPLE = "Has the customer on CLM-1010 had earlier claims?";
    private static final String INVESTIGATE = "Investigate CLM-1010: is this large claim suspicious?";
    private static final Map<String, String> TASKS = Map.of(Agents.POLICY, P10Data.POLICY_TASK,
            Agents.PAYMENTS, P10Data.PAYMENTS_TASK, Agents.SHOP, P10Data.SHOP_TASK,
            Agents.WEATHER, P10Data.WEATHER_TASK, Agents.PRIOR, P10Data.PRIOR_TASK);

    private final AgentTracer tracer = new AgentTracer();
    private final MockChatModel model = new MockChatModel(P10Script.NAME, P10Script.rules(), tracer);
    // Runs with many subagents: counted, not printed, so the console shows the lesson instead of 20 blocks.
    private final MockChatModel quiet = new MockChatModel(P10Script.NAME, P10Script.rules(), new AgentTracer(false));

    @Test
    void stage1_definitions_spawnTool_isolatedContext() {
        banner("STAGE 1a - agent definitions: name, tools, description (the coordinator chooses by description)");
        List<AgentDefinition> all = new ArrayList<>(List.of(Agents.coordinator()));
        all.addAll(Agents.subagents());
        all.forEach(a -> System.out.printf("  %-15s tools=%-45s %s%n", a.name(), a.allowedTools(), a.description()));
        assertThat(all.stream().filter(AgentDefinition::canSpawn).map(AgentDefinition::name)).containsExactly("coordinator");
        assertThatThrownBy(() -> new SubagentRunner(model, List.of(Agents.coordinator()), new InvestigationTools()))
                .hasMessageContaining("only the coordinator may spawn");

        banner("STAGE 1b - spawn_subagent is just a tool: this is what the coordinator model is shown");
        Coordinator coordinator = coordinator(model);
        ToolDefinition spawn = coordinator.tools().get(1).getToolDefinition();
        System.out.println("  name:        " + spawn.name() + "\n  description: " + spawn.description()
                + "\n  inputSchema: " + spawn.inputSchema().replaceAll("\\s+", " "));
        assertThat(coordinator.tools()).extracting(t -> t.getToolDefinition().name()).containsExactly("get_claim", "spawn_subagent");
        assertThat(spawn.inputSchema()).contains("\"agent\"", "\"task\"");

        banner("STAGE 1c - isolated context: the weather agent gets a thin task and nothing else");
        InvestigationTools tools = new InvestigationTools();
        SubagentRunner runner = new SubagentRunner(model, Agents.subagents(), tools);
        Handoff thin = runner.run(new SpawnRequest(Agents.WEATHER, P10Data.THIN_WEATHER_TASK));
        System.out.println("  handoff: findings=" + thin.findings() + " gaps=" + thin.gaps());
        assertThat(tracer.calls().get(0).messagesSent()).isEqualTo(2); // its system prompt + the task. That is all.
        assertThat(thin.findings()).isEmpty();
        assertThat(tools.callsTo("get_weather_events")).isZero();

        banner("STAGE 1d - the same agent, with a task that carries the facts");
        Handoff full = runner.run(new SpawnRequest(Agents.WEATHER, P10Data.WEATHER_TASK));
        full.findings().forEach(f -> System.out.println("  " + f));
        assertThat(full.findings()).extracting(f -> f.source().sourceId()).containsExactly("WX-2611-B");
    }

    @Test
    void stage2_oneAgentForSimple_parallelSpawnsForComplex() {
        banner("STAGE 2a - a simple question: the coordinator spawns ONE agent, not the whole team");
        Investigation simple = coordinator(model).investigate(SIMPLE);
        System.out.println("  REPLY: " + simple.report().replace("\n", "\n         "));
        assertThat(simple.rounds()).singleElement().satisfies(r ->
                assertThat(r.spawns()).extracting(SpawnRequest::agent).containsExactly(Agents.PRIOR));
        assertThat(simple.report()).contains("CLM-0788", "CLM-0912", "[CLM-0788 | claims-archive | 2023-12-11]");

        banner("STAGE 2b - a complex one: five spawns in ONE reply, run in parallel (300 ms simulated per agent)");
        SubagentRunner runner = new SubagentRunner(quiet, Agents.subagents(), new InvestigationTools())
                .simulatedLatency(Duration.ofMillis(300));
        Investigation inv = new Coordinator(quiet, runner, new ClaimTools()).investigate(INVESTIGATE);
        Round first = inv.rounds().get(0);
        List<Run> fanOut = runner.runs().subList(0, 5);
        fanOut.forEach(r -> System.out.printf("  %-15s virtual=%s  %4d ms -> %4d ms%n", r.agent(), r.virtualThread(),
                r.startMs(), r.endMs()));
        long wall = fanOut.stream().mapToLong(Run::endMs).max().orElseThrow()
                - fanOut.stream().mapToLong(Run::startMs).min().orElseThrow();
        long oneByOne = fanOut.stream().mapToLong(r -> r.endMs() - r.startMs()).sum();
        System.out.println("  wall-clock " + wall + " ms, one after another would be ~" + oneByOne + " ms");
        assertThat(first.spawns()).extracting(SpawnRequest::agent).containsExactlyElementsOf(Agents.SPECIALISTS);
        assertThat(fanOut).allMatch(Run::virtualThread);
        assertThat(wall).isLessThan(oneByOne / 2);

        banner("STAGE 2c - the scope split: every source is cited by exactly one agent (no duplicated work)");
        Map<String, String> citedBy = new HashMap<>();
        for (Handoff h : first.handoffs()) {
            System.out.println("  " + h.agent() + " covered '" + h.scope() + "'");
            h.findings().forEach(f -> assertThat(citedBy.put(f.source().sourceId(), h.agent())).isNull());
        }

        banner("STAGE 2d - a split that is too narrow: only repair-shop and payments were asked");
        Handoff narrow = runner.run(new SpawnRequest(Agents.SYNTHESIS,
                Handoffs.synthesisTask(List.of(byAgent(first, Agents.SHOP), byAgent(first, Agents.PAYMENTS)))));
        narrow.gaps().forEach(g -> System.out.println("  GAP " + g));
        assertThat(narrow.gaps()).filteredOn(g -> g.contains("not covered")).hasSize(3);
    }

    @Test
    void stage3_structuredHandoffs_scopedTools() {
        SubagentRunner runner = new SubagentRunner(quiet, Agents.subagents(), new InvestigationTools());
        List<SpawnRequest> requests = Agents.SPECIALISTS.stream().map(a -> new SpawnRequest(a, TASKS.get(a))).toList();
        List<Handoff> handoffs = runner.runAll(requests);

        banner("STAGE 3a - structured handoffs: findings and sources travel as data");
        Handoff structured = runner.run(new SpawnRequest(Agents.SYNTHESIS, Handoffs.synthesisTask(handoffs)));
        structured.findings().forEach(f -> System.out.println("  " + f));
        List<String> sourcesFound = handoffs.stream().flatMap(h -> h.findings().stream()).map(f -> f.source().sourceId()).toList();
        assertThat(structured.findings()).allMatch(f -> f.source() != null);
        assertThat(structured.findings()).extracting(f -> f.source().sourceId()).containsExactlyElementsOf(sourcesFound);

        banner("STAGE 3b - the same findings as prose: reads well, but every source is gone");
        Handoff prose = runner.run(new SpawnRequest(Agents.SYNTHESIS, Handoffs.proseSynthesisTask(handoffs)));
        prose.findings().stream().limit(3).forEach(f -> System.out.println("  " + f));
        System.out.println("  ...\n  GAP " + prose.gaps().get(0));
        assertThat(prose.findings()).hasSameSizeAs(structured.findings()).allMatch(f -> f.source() == null);

        banner("STAGE 3c - scoped tools: synthesis with verify_fact only vs with every data tool");
        Cost scoped = measure("synthesis, verify_fact only", m -> new SubagentRunner(m, Agents.subagents(), tools(m))
                .run(new SpawnRequest(Agents.SYNTHESIS, Handoffs.synthesisTask(handoffs))));
        Cost wide = measure("synthesis, all 7 tools", m -> new SubagentRunner(m, List.of(Agents.synthesisWithAllTools()),
                tools(m)).run(new SpawnRequest(Agents.SYNTHESIS, Handoffs.synthesisTask(handoffs))));
        printCosts(List.of(scoped, wide));
        System.out.println("  tool calls, scoped: verify_fact=" + scoped.tools.callsTo("verify_fact") + "; wide: "
                + InvestigationTools.DATA_TOOLS.stream().filter(t -> wide.tools.callsTo(t) > 0).toList()
                + " <- re-doing the specialists' work");
        assertThat(scoped.tools.callsTo("verify_fact")).isEqualTo(2);
        assertThat(InvestigationTools.DATA_TOOLS).allMatch(t -> scoped.tools.callsTo(t) == 0);
        assertThat(wide.tools.callsTo("get_repair_shop")).isEqualTo(1);
        assertThat(wide.tools.callsTo("verify_fact")).isZero();
        assertThat(wide.inputTokens).isGreaterThan(scoped.inputTokens);
    }

    @Test
    void stage4_goalPrompts_gapCheck_reDelegation() {
        SubagentRunner runner = new SubagentRunner(quiet, Agents.subagents(), new InvestigationTools());

        banner("STAGE 4a - SIMULATION: a task as numbered steps vs a task as goal + quality bar");
        Handoff steps = runner.run(new SpawnRequest(Agents.SHOP, P10Data.SHOP_STEPS_TASK));
        Handoff goal = runner.run(new SpawnRequest(Agents.SHOP, P10Data.SHOP_TASK));
        System.out.println("  steps -> " + steps.findings());
        System.out.println("  goal  -> " + goal.findings());
        assertThat(steps.findings()).hasSize(1);
        assertThat(goal.findings()).anyMatch(f -> f.statement().contains("INV-AD-5521"));

        banner("STAGE 4b - the full investigation: fan out, synthesise, close the gap, synthesise again");
        Investigation inv = coordinator(model).investigate(INVESTIGATE);
        for (Round r : inv.rounds()) {
            System.out.println("  ROUND " + r.number() + " spawned " + r.spawns().stream().map(SpawnRequest::agent).toList());
            r.handoffs().forEach(h -> System.out.println("      " + h.agent() + ": " + h.findings().size()
                    + " finding(s), gaps " + h.gaps()));
        }
        String followUp = inv.rounds().get(2).spawns().get(0).task();
        System.out.println("  FOLLOW-UP TASK (round 3):\n    " + followUp.replace("\n", "\n    "));
        System.out.println("  FINAL REPORT:\n    " + inv.report().replace("\n", "\n    "));
        assertThat(inv.rounds()).hasSize(4);
        assertThat(inv.rounds().get(1).handoffs().get(0).gaps()).singleElement().asString()
                .contains("nobody checked who repaired"); // the gap check, found by reading two handoffs together
        assertThat(inv.rounds().get(2).spawns()).extracting(SpawnRequest::agent).containsExactly(Agents.SHOP);
        assertThat(followUp).contains("[CLM-0788 | claims-archive | 2023-12-11]"); // earlier findings travel WITH the task
        assertThat(inv.rounds().get(3).handoffs().get(0).gaps()).isEmpty();
        assertThat(inv.report()).contains("INV-AD-3102", "INV-AD-4410", "counter-fraud");
        assertThat(inv.subagentRuns()).isEqualTo(8);
    }

    @Test
    void stage5_tokens_singleAgent_vs_multiAgent() {
        banner("STAGE 5 - the same two questions, one agent vs coordinator + subagents");
        Cost singleSimple = measure("single agent, simple question", m -> single(m, SIMPLE));
        Cost multiSimple = measure("multi-agent,  simple question", m -> coordinator(m).investigate(SIMPLE));
        Cost singleFull = measure("single agent, investigation", m -> single(m, INVESTIGATE));
        Cost multiFull = measure("multi-agent,  investigation", m -> coordinator(m).investigate(INVESTIGATE));
        printCosts(List.of(singleSimple, multiSimple, singleFull, multiFull));
        System.out.printf(Locale.ROOT, "  multi-agent investigation costs %.1fx the single agent%n", multiFull.cost / singleFull.cost);
        assertThat(multiSimple.cost).isGreaterThan(singleSimple.cost);
        assertThat(multiFull.cost).isGreaterThan(2 * singleFull.cost);
    }

    // ------------------------------------------------------------------ helpers

    /** Tokens and cost of one run, measured on its own model + tracer; the run's tools are kept for call counts. */
    private record Cost(String label, int calls, long inputTokens, long outputTokens, double cost, int maxInput,
            InvestigationTools tools) {
    }

    private final Map<MockChatModel, InvestigationTools> toolsByModel = new HashMap<>();

    private InvestigationTools tools(MockChatModel m) {
        return toolsByModel.computeIfAbsent(m, k -> new InvestigationTools());
    }

    private Cost measure(String label, Consumer<MockChatModel> run) {
        AgentTracer t = new AgentTracer(false);
        MockChatModel m = new MockChatModel(P10Script.NAME, P10Script.rules(), t);
        run.accept(m);
        int maxInput = t.calls().stream().mapToInt(AgentTracer.Call::inputTokens).max().orElse(0);
        return new Cost(label, t.calls().size(), t.totalInputTokens(), t.totalOutputTokens(), t.totalCost(), maxInput, tools(m));
    }

    private static void printCosts(List<Cost> costs) {
        System.out.printf("  %-31s %5s %9s %9s %10s %17s%n", "run", "calls", "tokens in", "out", "cost $", "biggest prompt");
        costs.forEach(c -> System.out.printf(Locale.ROOT, "  %-31s %5d %9d %9d %10.6f %17d%n", c.label, c.calls,
                c.inputTokens, c.outputTokens, c.cost, c.maxInput));
    }

    private Coordinator coordinator(MockChatModel m) {
        return new Coordinator(m, new SubagentRunner(m, Agents.subagents(), tools(m)), new ClaimTools());
    }

    /** The baseline: ONE ChatClient with every tool; its history holds every raw tool result. */
    private String single(MockChatModel m, String question) {
        return ChatClient.builder(m).defaultSystem(Agents.singleInvestigator().systemPrompt()).build()
                .prompt().user(question).tools(new ClaimTools(), tools(m)).call().content();
    }

    private static Handoff byAgent(Round round, String agent) {
        return round.handoffs().stream().filter(h -> h.agent().equals(agent)).findFirst().orElseThrow();
    }

    private static void banner(String title) {
        System.out.println();
        System.out.println("=".repeat(78));
        System.out.println(title);
        System.out.println("=".repeat(78));
    }
}
