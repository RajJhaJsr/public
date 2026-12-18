package com.learn.claimdesk;

import static com.learn.claimdesk.core.MockChatModel.END_TURN;
import static com.learn.claimdesk.core.MockChatModel.TOOL_USE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.model.tool.ToolCallLimitExceededException;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import com.learn.claimdesk.core.AgentTracer;
import com.learn.claimdesk.core.AgentTracer.Call;
import com.learn.claimdesk.core.MockChatModel;
import com.learn.claimdesk.core.tools.ClaimTools;
import com.learn.claimdesk.p02_loop.AgentLoop;
import com.learn.claimdesk.p02_loop.ClaimStatusAgent;
import com.learn.claimdesk.p02_loop.NaiveLoops;
import com.learn.claimdesk.p02_loop.NaiveLoops.StopRule;
import com.learn.claimdesk.p02_loop.P02Script;

/**
 * P2 - Tools and the agentic loop. Run alone: mvn test -Dtest=P02*
 * Good breakpoints: AgentLoop.oneRoundTripByHand, AgentLoop.run (the executeToolCalls line),
 * ClaimTools.getClaim, MockChatModel.call.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class P02LoopTest {

    // A new instance per test method: every stage starts with a fresh trace and an empty tool log.
    private final AgentTracer tracer = new AgentTracer();
    private final MockChatModel model = new MockChatModel(P02Script.NAME, P02Script.rules(), tracer);
    private final ClaimTools claimTools = new ClaimTools();
    private final ClaimStatusAgent agent = new ClaimStatusAgent(model, claimTools);

    @Test
    void stage1_oneToolRoundTripByHand() {
        banner("STAGE 1a - all the model sees of a tool: name, description, JSON input schema");
        for (ToolCallback tool : agent.toolCallbacks()) {
            ToolDefinition definition = tool.getToolDefinition();
            System.out.println(definition.name() + "\n  description : " + definition.description()
                    + "\n  input schema: " + definition.inputSchema());
        }
        ToolDefinition getClaim = definition("get_claim");
        assertThat(getClaim.inputSchema()).contains("\"claimId\"", "\"required\"");
        // A good description has an input example and says when NOT to use the tool.
        assertThat(getClaim.description()).contains("{\"claimId\": \"CLM-1001\"}", "use list_claim_documents");

        banner("STAGE 1b - one round trip: the model asks, the APP runs get_claim, the model answers");
        AgentLoop.Result result = agent.askOneRoundTrip(P02Script.STATUS_BY_ID);
        printHistory(result.history());
        System.out.println("answer: " + result.answer());

        assertThat(tracer.calls()).extracting(Call::stopReason).containsExactly(TOOL_USE, END_TURN);
        assertThat(claimTools.callLog()).containsExactly("get_claim(CLM-1001)");
        assertThat(result.history()).extracting(Message::getMessageType).containsExactly(
                MessageType.SYSTEM, MessageType.USER, MessageType.ASSISTANT, MessageType.TOOL, MessageType.ASSISTANT);
        AssistantMessage request = (AssistantMessage) result.history().get(2);
        ToolResponseMessage.ToolResponse toolResult = ((ToolResponseMessage) result.history().get(3)).getResponses().get(0);
        // The result carries the id of the call it answers: that is how the model pairs them.
        assertThat(toolResult.id()).isEqualTo(request.getToolCalls().get(0).id());
        // The record came back as JSON, which is what the model reads.
        assertThat(toolResult.responseData()).contains("\"status\":\"WITH_ASSESSOR\"", "\"statusSince\":\"2026-12-10\"");
        assertThat(result.answer()).isEqualTo(P02Script.STATUS_ANSWER);
    }

    @Test
    void stage2_fullLoopUntilEndTurn() {
        banner("STAGE 2 - the agentic loop: the model picks each next tool; the loop stops on end_turn");
        AgentLoop.Result result = agent.ask(P02Script.BURST_PIPE);
        printHistory(result.history());
        System.out.println("answer: " + result.answer());
        tracer.printTotals();

        assertThat(tracer.calls()).extracting(Call::stopReason).containsExactly(TOOL_USE, TOOL_USE, TOOL_USE, END_TURN);
        assertThat(claimTools.callLog()).containsExactly("get_policyholder(priya.shah@example.com)",
                "get_claim(CLM-1001)", "list_claim_documents(CLM-1001)");
        // Each tool round adds 2 messages (tool-call request + results) and everything is resent...
        assertThat(tracer.calls()).extracting(Call::messagesSent).containsExactly(2, 4, 6, 8);
        // ...so input tokens grow on every call of the same loop.
        List<Integer> inputTokens = tracer.calls().stream().map(Call::inputTokens).toList();
        assertThat(inputTokens).isSorted().doesNotHaveDuplicates();
        assertThat(result.history()).hasSize(9);
        assertThat(result.answer()).isEqualTo(P02Script.BURST_PIPE_ANSWER);
    }

    @Test
    void stage3_parallelToolCallsAndAFailingTool() {
        banner("STAGE 3a - two tool calls in ONE reply: run both, return both results in one message");
        AgentLoop.Result all = agent.ask(P02Script.ALL_CLAIMS);
        System.out.println("answer: " + all.answer());

        AssistantMessage request = (AssistantMessage) all.history().get(4);
        ToolResponseMessage results = (ToolResponseMessage) all.history().get(5);
        assertThat(request.getToolCalls()).extracting(AssistantMessage.ToolCall::name)
                .containsExactly("get_claim", "get_claim");
        assertThat(results.getResponses()).extracting(ToolResponseMessage.ToolResponse::id)
                .containsExactlyElementsOf(request.getToolCalls().stream().map(AssistantMessage.ToolCall::id).toList());
        assertThat(claimTools.callLog()).endsWith("get_claim(CLM-1001)", "get_claim(CLM-1002)");
        assertThat(tracer.calls()).hasSize(3); // two lookups cost one round trip, not two
        assertThat(all.answer()).isEqualTo(P02Script.ALL_CLAIMS_ANSWER);

        banner("STAGE 3b - a tool throws: the error goes back as a tool result and the loop carries on");
        AgentLoop.Result typo = agent.ask(P02Script.TYPO_ID);
        String error = ((ToolResponseMessage) typo.history().get(3)).getResponses().get(0).responseData();
        System.out.println("tool result the model received: " + error);
        System.out.println("answer: " + typo.answer());

        assertThat(error).startsWith("No claim with id 'CLM-1O01'");
        assertThat(typo.answer()).isEqualTo(P02Script.TYPO_ANSWER);
    }

    @Test
    void stage4_antiPatternsFailWhereTheLoopPasses() {
        banner("STAGE 4a - WRONG: stop as soon as the reply has text");
        String early = agent.askWithNaiveLoop(StopRule.WHEN_REPLY_HAS_TEXT, P02Script.BURST_PIPE);
        System.out.println("customer sees: " + early);
        assertThat(early).isEqualTo(P02Script.LOOKING_UP);
        assertThat(claimTools.callLog()).isEmpty(); // not one tool ran

        banner("STAGE 4b - WRONG: stop when the model says 'done'");
        String done = agent.askWithNaiveLoop(StopRule.WHEN_REPLY_SAYS_DONE, P02Script.BURST_PIPE);
        System.out.println("customer sees: " + done);
        assertThat(done).isEqualTo(P02Script.DONE_INTERIM);

        banner("STAGE 4c - WRONG: stop after " + NaiveLoops.FIXED_CALLS + " model calls, whatever happened");
        String cut = agent.askWithNaiveLoop(StopRule.AFTER_FIXED_CALLS, P02Script.BURST_PIPE);
        System.out.println("customer sees: " + cut);
        assertThat(cut).isEqualTo(P02Script.DONE_INTERIM); // half a job, returned as if complete
        assertThat(claimTools.callLog()).doesNotContain("list_claim_documents(CLM-1001)");

        banner("STAGE 4d - RIGHT: the stop reason decides; the cap only catches runaways, loudly");
        assertThat(agent.ask(P02Script.BURST_PIPE).answer()).isEqualTo(P02Script.BURST_PIPE_ANSWER);
        // The same limit as 4c, used as a safety net: it throws instead of returning half an answer.
        IllegalStateException capped = assertThrows(IllegalStateException.class,
                () -> new AgentLoop(model, NaiveLoops.FIXED_CALLS)
                        .run(agent.startMessages(P02Script.BURST_PIPE), agent.toolCallbacks()));
        System.out.println("cap of 3 -> " + capped.getMessage());
        assertThat(capped).hasMessageContaining("did not finish within 3 model calls");
        // SIMULATION: a stuck model asks for get_claim forever. The default cap stops it.
        IllegalStateException stuck = assertThrows(IllegalStateException.class,
                () -> agent.ask(P02Script.KEEP_CHECKING));
        System.out.println("stuck model -> " + stuck.getMessage());
        assertThat(stuck).hasMessageContaining("within " + AgentLoop.DEFAULT_MAX_MODEL_CALLS + " model calls");

        banner("STAGE 4e - a hard-coded sequence vs the model-driven loop when the question changes");
        String fixedForBurstPipe = agent.hardCodedAnswer(P02Script.BURST_PIPE);
        String fixedForCar = agent.hardCodedAnswer(P02Script.CAR_CLAIM);
        String agentForCar = agent.ask(P02Script.CAR_CLAIM).answer();
        System.out.println("hard-coded, burst pipe question: " + fixedForBurstPipe);
        System.out.println("hard-coded, car question       : " + fixedForCar);
        System.out.println("agent loop, car question       : " + agentForCar);

        assertThat(fixedForBurstPipe).startsWith("Claim CLM-1001"); // the question it was written for
        assertThat(fixedForCar).startsWith("Claim CLM-1001");       // WRONG claim: it always takes the first
        assertThat(agentForCar).isEqualTo(P02Script.CAR_ANSWER);    // the model picked the MOTOR claim
    }

    @Test
    void stage5_sameScenarioThroughChatClient() {
        banner("STAGE 5a - the hand-written loop, for comparison");
        AgentLoop.Result handWritten = agent.ask(P02Script.BURST_PIPE);
        int loopCallCount = tracer.calls().size();

        banner("STAGE 5b - ChatClient: its ToolCallingAdvisor runs the same loop for us");
        ChatResponse response = agent.askWithChatClient(P02Script.BURST_PIPE);
        List<Call> loopCalls = tracer.calls().subList(0, loopCallCount);
        List<Call> clientCalls = tracer.calls().subList(loopCallCount, tracer.calls().size());

        System.out.println("call | hand-written loop          | ChatClient + ToolCallingAdvisor");
        for (int i = 0; i < loopCalls.size(); i++) {
            Call a = loopCalls.get(i);
            Call b = clientCalls.get(i);
            System.out.printf(Locale.ROOT, "  %d  | %-8s msgs=%d in=%4d | %-8s msgs=%d in=%4d%n", i + 1,
                    a.stopReason(), a.messagesSent(), a.inputTokens(), b.stopReason(), b.messagesSent(), b.inputTokens());
        }
        Usage usage = response.getMetadata().getUsage();
        System.out.println("ChatClient answer: " + response.getResult().getOutput().getText());
        System.out.println("ChatClient usage (summed over all rounds): in=" + usage.getPromptTokens()
                + " out=" + usage.getCompletionTokens());

        // Same requests, same order, same answer: the advisor IS the loop from stage 2.
        assertThat(clientCalls).extracting(Call::stopReason).containsExactlyElementsOf(
                loopCalls.stream().map(Call::stopReason).toList());
        assertThat(clientCalls).extracting(Call::inputTokens).containsExactlyElementsOf(
                loopCalls.stream().map(Call::inputTokens).toList());
        assertThat(response.getResult().getOutput().getText()).isEqualTo(handWritten.answer());
        // You get one ChatResponse; its usage is the total of every round, not just the last call.
        assertThat(usage.getPromptTokens()).isEqualTo(clientCalls.stream().mapToInt(Call::inputTokens).sum());

        banner("STAGE 5c - ChatClient's own safety net: at most " + ClaimStatusAgent.MAX_CALLS_PER_TOOL
                + " calls per tool per turn");
        Generation stuck = agent.askWithChatClient(P02Script.KEEP_CHECKING).getResult();
        System.out.println("finish reason: " + stuck.getMetadata().getFinishReason());
        System.out.println("reply text   : " + stuck.getOutput().getText());

        // No exception: the breach comes back AS the reply. Check the finish reason before showing it.
        assertThat(stuck.getMetadata().getFinishReason()).isEqualTo(ToolCallLimitExceededException.FINISH_REASON);
        assertThat(stuck.getOutput().getText()).contains("Tool call limit (3) exceeded for tool 'get_claim'");
    }

    private ToolDefinition definition(String name) {
        return agent.toolCallbacks().stream().map(ToolCallback::getToolDefinition)
                .filter(d -> d.name().equals(name)).findFirst().orElseThrow();
    }

    /** The conversation the loop built, one line per message. */
    private static void printHistory(List<Message> history) {
        System.out.println("history (" + history.size() + " messages):");
        for (int i = 0; i < history.size(); i++) {
            Message message = history.get(i);
            String detail = message.getText();
            if (message instanceof AssistantMessage assistant && assistant.hasToolCalls()) {
                detail = (detail == null || detail.isBlank() ? "" : "\"" + detail + "\" + ") + "tool calls "
                        + assistant.getToolCalls().stream().map(c -> c.name() + c.arguments()).toList();
            }
            if (message instanceof ToolResponseMessage results) {
                detail = results.getResponses().size() + " result(s) for "
                        + results.getResponses().stream().map(ToolResponseMessage.ToolResponse::name).toList();
            }
            String flat = detail == null ? "" : detail.replace("\n", " / ");
            System.out.printf("  %d. %-9s %s%n", i + 1, message.getMessageType(),
                    flat.length() <= 100 ? flat : flat.substring(0, 97) + "...");
        }
    }

    private static void banner(String title) {
        System.out.println();
        System.out.println("=".repeat(78));
        System.out.println(title);
        System.out.println("=".repeat(78));
    }
}
