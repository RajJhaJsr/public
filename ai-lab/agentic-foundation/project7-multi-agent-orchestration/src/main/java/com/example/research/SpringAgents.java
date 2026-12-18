package com.example.research;

import com.anthropic.models.messages.*;
import com.example.research.core.*;

import static com.example.research.core.Domain.*;
import static com.example.research.core.Ports.*;

import java.util.*;
import java.util.function.Function;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.*;
import org.springframework.ai.model.tool.*;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real Spring AI calls and tool dispatch; all model decisions are scripted for reproducibility.
 */
public final class SpringAgents implements Planner, Worker {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final ScriptedPlanner oracle = new ScriptedPlanner();
    private final boolean trace;

    public SpringAgents(boolean trace) {
        this.trace = trace;
    }

    public List<Task> initial(Request r) {
        return plan(r, List.of(), oracle.initial(r));
    }

    public List<Task> refine(Request r, List<Result> prior) {
        synthesisPlan(r, prior);
        return plan(r, prior, oracle.refine(r, prior));
    }

    /**
     * Task tool admits proposed subtasks; host performs parallel dispatch after the model turn.
     */
    public static final class DelegateTool {
        private final Map<String, Task> allowed;
        private final List<Task> admitted = new ArrayList<>();

        public DelegateTool(List<Task> tasks) {
            allowed = new HashMap<>();
            tasks.forEach(t -> allowed.put(t.id(), t));
        }

        @Tool(name = "delegate_task", description = "Submit one approved task ID for coordinator-managed parallel execution. No direct worker-to-worker calls.")
        public synchronized String delegate(@ToolParam(description = "Task ID from the candidate task list") String taskId) {
            Task t = allowed.get(taskId);
            if (t == null || admitted.contains(t)) throw new IllegalArgumentException("Invalid task ID");
            admitted.add(t);
            return "ADMITTED:" + taskId;
        }

        public synchronized List<Task> admitted() {
            return List.copyOf(admitted);
        }
    }

    private List<Task> plan(Request r, List<Result> prior, List<Task> candidates) {
        var tool = new DelegateTool(candidates);
        var model = new Stub(p -> {
            if (!responses(p).isEmpty() || candidates.isEmpty()) return text("Delegation plan complete");
            return calls(candidates.stream().map(t -> new AssistantMessage.ToolCall("call-" + t.id(), "function", "delegate_task", JSON.writeValueAsString(Map.of("taskId", t.id())))).toList());
        }, trace);
        // No raw worker transcript or reasoning. Full compact typed outputs include metadata.
        String input = "GOAL: " + r.question() + "\nREQUIRED TOPICS: " + r.topics() + "\nCOVERAGE: " + Synthesis.report(r, prior).coverage() + "\nPRIOR STRUCTURED RESULTS: " + JSON.writeValueAsString(prior) + "\nCANDIDATE TASKS: " + JSON.writeValueAsString(candidates);
        var outcome = run(model, "Coordinator: cover all requested topics; partition scope, preserve provenance, recover only missing evidence. Select relevant candidate tasks; do not expand scope.", input, tool);
        if (outcome.status() != ManualAgent.Status.COMPLETED)
            throw new IllegalStateException("Planner: " + outcome.detail());
        return tool.admitted();
    }

    public static final class SearchTool {
        private final Task t;
        private final FixtureGateway g;

        public SearchTool(Task t, FixtureGateway g) {
            this.t = t;
            this.g = g;
        }

        @Tool(name = "search_public", description = "Search synthetic public financial releases for the assigned topic only")
        public Result search(@ToolParam(description = "Assigned topic enum name") String topic) {
            return g.fetch(t, "search_public", Topic.valueOf(topic));
        }
    }

    public static final class DocumentTool {
        private final Task t;
        private final FixtureGateway g;

        public DocumentTool(Task t, FixtureGateway g) {
            this.t = t;
            this.g = g;
        }

        @Tool(name = "load_document", description = "Load approved synthetic financial document for assigned topic; no arbitrary URL")
        public Result load(@ToolParam(description = "Assigned topic enum name") String topic) {
            return g.fetch(t, "load_document", Topic.valueOf(topic));
        }
    }

    public static final class AlternateTool {
        private final Task t;
        private final FixtureGateway g;

        public AlternateTool(Task t, FixtureGateway g) {
            this.t = t;
            this.g = g;
        }

        @Tool(name = "search_alternate", description = "Search approved fallback source for assigned topic only")
        public Result search(@ToolParam(description = "Assigned topic enum name") String topic) {
            return g.fetch(t, "search_alternate", Topic.valueOf(topic));
        }
    }

    public static final class VerifyTool {
        private final List<Claim> claims;

        public VerifyTool(List<Claim> claims) {
            this.claims = List.copyOf(claims);
        }

        @Tool(name = "verify_fact", description = "Retrieve an already supplied claim and evidence by ID; no new web search")
        public List<Claim> verify(@ToolParam(description = "Known claim ID") String claimId) {
            return FixtureGateway.verifyFact(Registry.get(Role.SYNTHESIS), claimId, claims).stream().toList();
        }
    }

    public Result run(Definition d, Task t, Context c, FixtureGateway g) {
        Object tool = switch (d.role()) {
            case SEARCH -> new SearchTool(t, g);
            case ANALYSIS -> new DocumentTool(t, g);
            case ALTERNATIVE -> new AlternateTool(t, g);
            case SYNTHESIS -> throw new SecurityException("Not a retrieval worker");
        };
        String toolName = Registry.tool(d.role());
        var model = new Stub(p -> {
            var results = responses(p);
            if (results.isEmpty())
                return calls(List.of(new AssistantMessage.ToolCall("worker-1", "function", toolName, JSON.writeValueAsString(Map.of("topic", c.scope().name())))));
            return text(results.getLast().responseData());
        }, trace);
        var outcome = run(model, d.systemPrompt(), Synthesis.compact(c, 8) + "\nTASK: " + t.query(), tool);
        if (outcome.status() != ManualAgent.Status.COMPLETED)
            throw new IllegalStateException("Worker: " + outcome.detail());
        // Parse tool result directly from history, not model-rephrased claims. Model final text is not trusted evidence.
        var raw = outcome.history().stream().filter(ToolResponseMessage.class::isInstance).map(ToolResponseMessage.class::cast).flatMap(m -> m.getResponses().stream()).toList();
        if (raw.size() != 1) throw new IllegalStateException("Expected one structured tool response");
        return JSON.readValue(raw.getFirst().responseData(), Result.class);
    }

    public String verify(List<Claim> supplied, String id) {
        var model = new Stub(p -> {
            var rs = responses(p);
            return rs.isEmpty() ? calls(List.of(new AssistantMessage.ToolCall("verify-1", "function", "verify_fact", JSON.writeValueAsString(Map.of("claimId", id))))) : text(rs.getLast().responseData());
        }, trace);
        return run(model, Registry.get(Role.SYNTHESIS).systemPrompt(), "Supplied claim IDs: " + supplied.stream().map(Claim::id).toList(), new VerifyTool(supplied)).detail();
    }

    public record SynthesisPlan(List<String> claimIds, String note) {
    }

    /**
     * Separate fresh synthesis request: model output is a proposed outline; host preserves all evidence.
     */
    public SynthesisPlan synthesisPlan(Request request, List<Result> results) {
        var ids = Synthesis.claims(results).stream().map(Claim::id).distinct().toList();
        var model = new Stub(p -> text(JSON.writeValueAsString(new SynthesisPlan(ids, "Keep unresolved comparisons and coverage gaps visible"))), trace);
        var plan = ChatClient.builder(model).build().prompt().system(Registry.get(Role.SYNTHESIS).systemPrompt()).user("Question: " + request.question() + "\nKey findings and coverage: " + Synthesis.report(request, results).coverage() + "\nStructured results: " + JSON.writeValueAsString(results)).call().entity(SynthesisPlan.class, s -> s.validateSchema());
        if (plan == null || !new HashSet<>(plan.claimIds()).equals(new HashSet<>(ids)))
            throw new IllegalStateException("Synthesis lost or invented claim IDs");
        return plan;
    }

    public enum Choice {AUTO, ANY, FORCED, NONE}

    /**
     * Provider options are real; their behavior is simulated, then independently validated.
     */
    public String choice(Choice mode, boolean violate) {
        var task = new Task("choice", Role.ANALYSIS, Topic.REVENUE, "extract metadata");
        var tool = new DocumentTool(task, new FixtureGateway(Scenario.NORMAL));
        var choice = switch (mode) {
            case AUTO -> ToolChoice.ofAuto(ToolChoiceAuto.builder().build());
            case ANY -> ToolChoice.ofAny(ToolChoiceAny.builder().build());
            case NONE -> ToolChoice.ofNone(ToolChoiceNone.builder().build());
            case FORCED ->
                    com.anthropic.models.messages.ToolChoice.ofTool(com.anthropic.models.messages.ToolChoiceTool.builder().name("load_document").build());
        };
        var options = org.springframework.ai.anthropic.AnthropicChatOptions.builder().toolChoice(choice).toolCallbacks(List.of(ToolCallbacks.from(tool))).build();
        var prompt = new Prompt(List.of(new SystemMessage("Extract source metadata first from the assigned document."), new UserMessage("Revenue document")), options);
        var model = new Stub(p -> {
            if (!(p.getOptions() instanceof org.springframework.ai.anthropic.AnthropicChatOptions a) || !choice.equals(a.getToolChoice()))
                throw new IllegalStateException("Choice missing");
            if (violate || mode == Choice.NONE || mode == Choice.AUTO) return text("No tool requested");
            return calls(List.of(new AssistantMessage.ToolCall("choice-1", "function", "load_document", JSON.writeValueAsString(Map.of("topic", "REVENUE")))));
        }, trace);
        var response = model.call(prompt);
        var requested = response.getResult().getOutput().getToolCalls();
        if (requested.isEmpty()) {
            if (mode == Choice.ANY || mode == Choice.FORCED) throw new IllegalStateException("Required tool missing");
            return "No tool (allowed)";
        }
        if (mode == Choice.NONE || requested.size() != 1 || !requested.getFirst().name().equals("load_document"))
            throw new IllegalStateException("Choice or scope violation");
        return ToolCallingManager.builder().build().executeToolCalls(prompt, response).conversationHistory().stream().filter(ToolResponseMessage.class::isInstance).map(ToolResponseMessage.class::cast).flatMap(m -> m.getResponses().stream()).findFirst().orElseThrow().responseData();
    }

    private ManualAgent.Outcome run(ChatModel model, String system, String user, Object tool) {
        var options = ToolCallingChatOptions.builder().toolCallbacks(List.of(ToolCallbacks.from(tool))).build();
        return new ManualAgent(model, ToolCallingManager.builder().build()).run(new Prompt(List.of(new SystemMessage(system), new UserMessage(user)), options), ManualAgent.Budget.defaults());
    }

    private static List<ToolResponseMessage.ToolResponse> responses(Prompt p) {
        return p.getInstructions().stream().filter(ToolResponseMessage.class::isInstance).map(ToolResponseMessage.class::cast).flatMap(m -> m.getResponses().stream()).toList();
    }

    private static ChatResponse calls(List<AssistantMessage.ToolCall> calls) {
        return response(AssistantMessage.builder().content("").toolCalls(calls).build(), FinishReasonCategory.TOOL_CALL, "tool_use");
    }

    private static ChatResponse text(String value) {
        return response(AssistantMessage.builder().content(value).build(), FinishReasonCategory.COMPLETED, "end_turn");
    }

    private static ChatResponse response(AssistantMessage m, FinishReasonCategory category, String reason) {
        return new ChatResponse(List.of(new Generation(m, ChatGenerationMetadata.builder().finishReason(reason).finishReasonCategory(category).build())));
    }

    static final class Stub implements ChatModel {
        private final Function<Prompt, ChatResponse> script;
        private final boolean trace;

        Stub(Function<Prompt, ChatResponse> script, boolean trace) {
            this.script = script;
            this.trace = trace;
        }

        @Override
        public ChatOptions getOptions() {
            return ToolCallingChatOptions.builder().build();
        }

        @Override
        public ChatResponse call(Prompt p) {
            if (trace)
                System.out.println("MODEL INPUT: " + p.getInstructions().stream().map(Message::getText).toList());
            return script.apply(p);
        }

        @Override
        public Flux<ChatResponse> stream(Prompt p) {
            return Flux.defer(() -> Flux.just(call(p)));
        }
    }
}
