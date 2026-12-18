package com.learn.claimdesk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.core.io.ClassPathResource;

import com.learn.claimdesk.core.AgentTracer;
import com.learn.claimdesk.core.FaultInjector;
import com.learn.claimdesk.core.FaultInjector.Fault;
import com.learn.claimdesk.core.MockChatModel;
import com.learn.claimdesk.core.Tokens;
import com.learn.claimdesk.core.tools.ClaimTools;
import com.learn.claimdesk.p02_loop.AgentLoop;
import com.learn.claimdesk.p03_tooldesign.DocumentTools;
import com.learn.claimdesk.p03_tooldesign.KeywordToolRouter;
import com.learn.claimdesk.p03_tooldesign.McpBridge;
import com.learn.claimdesk.p03_tooldesign.P03Script;
import com.learn.claimdesk.p03_tooldesign.P03Script.RoutingCase;
import com.learn.claimdesk.p03_tooldesign.PayoutTools;
import com.learn.claimdesk.p03_tooldesign.ToolCatalogs;
import com.learn.claimdesk.p03_tooldesign.ToolResult;

import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.Tool;

/**
 * P3 - Tool design and tool errors. Run alone: mvn test -Dtest=P03*
 * Good breakpoints: KeywordToolRouter.rank, DocumentTools.withDocument, PayoutTools.approvePayout
 * (the faults.check line), FaultInjector.check, McpBridge constructor.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class P03ToolDesignTest {

    private final AgentTracer tracer = new AgentTracer();
    private final FaultInjector faults = new FaultInjector();
    private final ClaimTools claimTools = new ClaimTools();
    private final DocumentTools documentTools = new DocumentTools(faults);
    private final PayoutTools payoutTools = new PayoutTools(faults);
    // Routing runs 40+ calls: no tracer there, the stages print a table instead.
    private final MockChatModel router = new MockChatModel(P03Script.NAME + "/routing", P03Script.routingRules());
    private final MockChatModel model = new MockChatModel(P03Script.NAME, P03Script.agentRules(), tracer);
    private final String systemPrompt = PromptTemplate.builder()
            .resource(new ClassPathResource("prompts/v1/tool-design-system.st"))
            .variables(Map.of("insurer", "Kestrel Mutual")).build().render();

    @Test
    void stage1_descriptionsDecideWhichToolIsPicked() {
        banner("STAGE 1a - two near-identical descriptions vs renamed, rewritten tools");
        List<String> questions = List.of("What is the status of claim CLM-1001?",
                "Which documents have you received for claim CLM-1001?");
        List<String> vague = new ArrayList<>();
        List<String> clear = new ArrayList<>();
        for (String question : questions) {
            System.out.println("Q: " + question);
            vague.add(pick(question, systemPrompt, ToolCatalogs.vaguePair(), true));
            clear.add(pick(question, systemPrompt, ToolCatalogs.clearPair(claimTools), true));
        }
        // Vague: a tie every time, so the first-listed tool wins, even for the documents question.
        assertThat(vague).containsExactly("get_claim_info", "get_claim_info");
        assertThat(clear).containsExactly("get_claim", "list_claim_documents");

        banner("STAGE 1b - one 'always' line in the system prompt beats good descriptions");
        List<ToolCallback> five = ToolCatalogs.focusedFive(claimTools, documentTools);
        String withoutLine = pick(questions.get(0), systemPrompt, five, true);
        String withLine = pick(questions.get(0), systemPrompt + "\n" + P03Script.PUSHY_LINE, five, true);
        assertThat(withoutLine).isEqualTo("get_claim");
        assertThat(withLine).isEqualTo("summarize_document"); // wrong tool, pushed by the system prompt

        banner("STAGE 1c - routing accuracy over " + P03Script.ROUTING_CASES.size() + " requests: 5 tools vs 18");
        List<ToolCallback> eighteen = ToolCatalogs.eighteen(claimTools, documentTools);
        int right5 = 0;
        int right18 = 0;
        System.out.printf("%-72s | %-24s | %s%n", "request", "5 tools", "18 tools");
        for (RoutingCase c : P03Script.ROUTING_CASES) {
            String with5 = pick(c.request(), systemPrompt, five, false);
            String with18 = pick(c.request(), systemPrompt, eighteen, false);
            right5 += with5.equals(c.expectedTool()) ? 1 : 0;
            right18 += with18.equals(c.expectedTool()) ? 1 : 0;
            System.out.printf("%-72s | %-24s | %s%n", cut(c.request(), 72), mark(with5, c), mark(with18, c));
        }
        int n = P03Script.ROUTING_CASES.size();
        System.out.printf("accuracy: 5 tools %d/%d, 18 tools %d/%d%n", right5, n, right18, n);
        // Every tool definition is sent with EVERY request, so 13 extra tools also cost input tokens each call.
        int tokens5 = Tokens.estimateInput(prompt(P03Script.ROUTING_CASES.get(0).request(), systemPrompt, five));
        int tokens18 = Tokens.estimateInput(prompt(P03Script.ROUTING_CASES.get(0).request(), systemPrompt, eighteen));
        System.out.printf("input tokens per call: 5 tools %d, 18 tools %d%n", tokens5, tokens18);
        assertThat(right5).isEqualTo(n);
        assertThat(right18).isLessThan(right5); // the misses are near-duplicates winning on a shared word
        assertThat(tokens18).isGreaterThan(tokens5);
    }

    @Test
    void stage2_splitAGenericToolIntoFocusedOnes() {
        List<String> requests = List.of(
                "What is the total on invoice DOC-5003 for claim CLM-1001?",
                "Summarize the adjuster note DOC-5004 for claim CLM-1001",
                "Verify the statement that the plumber charged 534.60 on DOC-5003, claim CLM-1001");
        List<ToolCallback> generic = List.of(ToolCatalogs.analyzeDocument(documentTools));
        List<ToolCallback> focused = ToolCatalogs.focusedFive(claimTools, documentTools).stream()
                .filter(t -> !t.getToolDefinition().name().matches("get_claim|list_claim_documents")).toList();

        banner("STAGE 2a - BEFORE: one generic analyze_document(documentId, task)");
        List<String> genericResults = new ArrayList<>();
        for (String request : requests) {
            genericResults.add(runPicked(request, generic));
        }
        banner("STAGE 2b - AFTER: extract_invoice_totals, summarize_document, verify_statement_against_document");
        List<String> focusedResults = new ArrayList<>();
        for (String request : requests) {
            focusedResults.add(runPicked(request, focused));
        }
        // The generic tool returns raw text: the model must still find, add and compare the numbers itself.
        assertThat(genericResults).allSatisfy(r -> assertThat(r).doesNotContain("statedTotal", "verdict"));
        // The focused tools return the answer as named fields, already computed by code.
        assertThat(focusedResults.get(0)).contains("\"statedTotal\":534.60", "\"itemsAddUp\":true");
        assertThat(focusedResults.get(1)).contains("\"type\":\"ADJUSTER_NOTE\"", "\"extract\"");
        assertThat(focusedResults.get(2)).contains("\"verdict\":\"SUPPORTED\"");
    }

    @Test
    void stage3_structuredErrorsChangeTheAgentsReply() {
        List<ToolCallback> tools = agentTools(ToolCallbacks.from(documentTools));

        banner("STAGE 3a - TRANSIENT: the first search times out; the agent retries once, same input");
        faults.failNext("find_claim_documents", Fault.TIMEOUT);
        AgentLoop.Result transientRun = ask(P03Script.POLICE, tools);
        assertThat(transientRun.answer()).isEqualTo(P03Script.POLICE_FOUND);
        assertThat(toolCalls(transientRun, "find_claim_documents")).hasSize(2);

        banner("STAGE 3b - VALIDATION: a malformed id; the agent FIXES the input instead of repeating it");
        AgentLoop.Result validationRun = ask(P03Script.POLICE_TYPO, tools);
        assertThat(validationRun.answer()).isEqualTo(P03Script.POLICE_FOUND);
        assertThat(toolCalls(validationRun, "find_claim_documents"))
                .containsExactly("{\"claimId\":\"CLM 1002\",\"type\":\"POLICE_REPORT\"}",
                        "{\"claimId\":\"CLM-1002\",\"type\":\"POLICE_REPORT\"}");

        banner("STAGE 3c - BUSINESS: pay a claim that is not approved; explain, don't retry");
        AgentLoop.Result businessRun = ask(P03Script.PAY_NOT_APPROVED, tools);
        assertThat(businessRun.answer()).isEqualTo(P03Script.NOT_APPROVED_ANSWER);
        assertThat(toolCalls(businessRun, "approve_payout")).hasSize(1);
        assertThat(payoutTools.ledger()).isEmpty();

        banner("STAGE 3d - PERMISSION: a document from another claim; no retry, escalate");
        AgentLoop.Result permissionRun = ask(P03Script.FOREIGN_DOC, tools);
        assertThat(permissionRun.answer()).isEqualTo(P03Script.ESCALATED_ANSWER);
        assertThat(lastToolResult(permissionRun)).contains("\"isRetryable\":false").doesNotContain("CLM-1002");

        banner("STAGE 3e - 'nothing found' is a success; 'could not search' is a failure");
        ToolResult none = documentTools.findClaimDocuments("CLM-1001", "POLICE_REPORT");
        System.out.println("CLM-1001 has no police report -> isError=" + none.isError() + ", data=" + none.data());
        assertThat(none.isError()).isFalse();
        assertThat((List<?>) none.data()).isEmpty();

        faults.failAlways("find_claim_documents", Fault.TIMEOUT); // the document store is down
        System.out.println("--- outage, honest tool:");
        String honest = ask(P03Script.POLICE, tools).answer();
        System.out.println("--- outage, tool that hides errors as an empty list:");
        List<ToolCallback> hiding = agentTools(ToolCatalogs.findClaimDocumentsHidingErrors(documentTools));
        String misled = ask(P03Script.POLICE, hiding).answer();
        System.out.println("honest tool  -> customer sees: " + honest);
        System.out.println("hiding tool  -> customer sees: " + misled);
        assertThat(honest).isEqualTo(P03Script.POLICE_TRY_LATER);
        assertThat(misled).isEqualTo(P03Script.POLICE_NONE); // WRONG: DOC-5006 exists; the customer resends it
    }

    @Test
    void stage4_idempotentPayoutsTimeoutsAndConstrainedTools() {
        banner("STAGE 4a - idempotency: the same key twice pays once; a new key per attempt pays twice");
        PayoutTools demo = new PayoutTools(new FaultInjector());
        ToolResult first = demo.approvePayout("CLM-1006", new BigDecimal("9800.00"), "payout-CLM-1006-1");
        ToolResult again = demo.approvePayout("CLM-1006", new BigDecimal("9800.00"), "payout-CLM-1006-1");
        System.out.println("first : " + first.data() + "\nrepeat: " + again.data() + "\nledger: " + demo.ledger());
        assertThat(demo.ledger()).hasSize(1);
        assertThat(((PayoutTools.Payout) again.data()).alreadyProcessed()).isTrue();
        demo.approvePayout("CLM-1006", new BigDecimal("9800.00"), "payout-CLM-1006-retry"); // a fresh key
        System.out.println("after a retry with a NEW key, ledger has " + demo.ledger().size() + " payments");
        assertThat(demo.ledger()).hasSize(2); // paid twice: the key must be made once per payment

        banner("STAGE 4b - the payment succeeds but its reply times out; the agent retries with the SAME key");
        faults.failNext("approve_payout", Fault.TIMEOUT);
        AgentLoop.Result run = ask(P03Script.PAY_APPROVED, agentTools(ToolCallbacks.from(documentTools)));
        System.out.println("ledger: " + payoutTools.ledger());
        assertThat(run.answer()).isEqualTo(P03Script.PAID_ANSWER);
        assertThat(toolCalls(run, "approve_payout")).hasSize(2);
        assertThat(payoutTools.ledger()).hasSize(1); // two calls, one payment

        banner("STAGE 4c - load_claim_document(claimId, documentId) vs fetch_url(anyUrl)");
        ToolResult own = documentTools.loadClaimDocument("CLM-1001", "DOC-5004");
        ToolResult foreign = documentTools.loadClaimDocument("CLM-1001", "DOC-5006");
        ToolResult url = documentTools.loadClaimDocument("CLM-1001", "http://payments.internal/export?all=true");
        String fetched = ToolCatalogs.fetchUrl().call("{\"url\":\"http://payments.internal/export?all=true\"}");
        System.out.println("own document : " + own.data());
        System.out.println("other claim  : " + foreign.category() + " - " + foreign.messageForModel());
        System.out.println("a URL        : " + url.category() + " - " + url.messageForModel());
        System.out.println("fetch_url    : " + fetched + "   <- nothing in the tool can say no");
        assertThat(((DocumentTools.DocumentView) own.data()).truncated()).isTrue(); // capped at 400 chars
        assertThat(foreign.category()).isEqualTo(ToolResult.Category.PERMISSION);
        assertThat(url.category()).isEqualTo(ToolResult.Category.VALIDATION);
        assertThat(fetched).startsWith("200 OK");
    }

    @Test
    void stage5_realMcpServerAndClientInOneJvm() {
        List<ToolCallback> exposed = new ArrayList<>();
        exposed.addAll(List.of(ToolCallbacks.from(claimTools)).stream()
                .filter(t -> t.getToolDefinition().name().equals("get_claim")).toList());
        exposed.addAll(List.of(ToolCallbacks.from(documentTools)).stream()
                .filter(t -> t.getToolDefinition().name().equals("extract_invoice_totals")).toList());

        try (McpBridge bridge = new McpBridge(exposed)) {
            banner("STAGE 5a - the raw MCP client: tools/list and tools/call over JSON-RPC");
            List<Tool> listed = bridge.client().tools().list().tools();
            listed.forEach(t -> System.out.println("server offers: " + t.name()));
            CallToolResult ok = bridge.client().tool("extract_invoice_totals")
                    .arguments(Map.of("claimId", "CLM-1001", "documentId", "DOC-5003")).call();
            CallToolResult failed = bridge.client().tool("get_claim").arguments(Map.of("claimId", "CLM-9999")).call();
            System.out.println("ok     -> isError=" + ok.isError() + " " + ok.content());
            System.out.println("failed -> isError=" + failed.isError() + " " + failed.content());
            assertThat(listed).extracting(Tool::name).containsExactlyInAnyOrder("get_claim", "extract_invoice_totals");
            assertThat(ok.isError()).isFalse();
            assertThat(failed.isError()).isTrue(); // the exception became an MCP error result

            banner("STAGE 5b - the same tools as Spring AI ToolCallbacks, used by the P2 agent loop");
            List<ToolCallback> remote = bridge.toolCallbacks();
            remote.forEach(t -> System.out.println("agent sees: " + t.getToolDefinition().name()));
            AgentLoop.Result run = ask(P03Script.INVOICE_TOTAL, remote);
            assertThat(run.answer()).isEqualTo(P03Script.INVOICE_ANSWER);
            assertThat(toolCalls(run, "claimdesk_docs_extract_invoice_totals")).hasSize(1);

            banner("STAGE 5c - an MCP isError result reaches Spring AI as a ToolExecutionException");
            ToolCallback remoteGetClaim = remote.stream()
                    .filter(t -> t.getToolDefinition().name().endsWith("get_claim")).findFirst().orElseThrow();
            ToolExecutionException error = assertThrows(ToolExecutionException.class,
                    () -> remoteGetClaim.call("{\"claimId\":\"CLM-9999\"}"));
            System.out.println("exception: " + error.getMessage());
            // ToolCallingManager turns this exception into a tool result, as in P2 stage 3b.
            assertThat(error.getCause().getMessage()).contains("No claim with id 'CLM-9999'");
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Sends one request with these tools to the routing mock; returns the tool it asked for. */
    private String pick(String request, String system, List<ToolCallback> tools, boolean explain) {
        AssistantMessage reply = router.call(prompt(request, system, tools)).getResult().getOutput();
        String chosen = reply.getToolCalls().get(0).name();
        if (explain) {
            var ranking = KeywordToolRouter.rank(request, system, tools.stream().map(ToolCallback::getToolDefinition).toList());
            System.out.println("  picked " + chosen + "   ranking: " + ranking.stream()
                    .map(s -> s.tool() + "=" + s.points() + s.why()).toList());
        }
        return chosen;
    }

    /** Lets the routing mock pick a tool and its arguments, then runs that tool; returns the result. */
    private String runPicked(String request, List<ToolCallback> tools) {
        AssistantMessage.ToolCall call = router.call(prompt(request, systemPrompt, tools)).getResult().getOutput()
                .getToolCalls().get(0);
        ToolCallback tool = tools.stream().filter(t -> t.getToolDefinition().name().equals(call.name())).findFirst()
                .orElseThrow();
        String result = tool.call(call.arguments());
        System.out.printf(Locale.ROOT, "Q: %s%n  model asks: %s %s%n  result (%d tokens): %s%n", request, call.name(),
                call.arguments(), Tokens.estimate(result), result.replace("\n", " / "));
        return result;
    }

    private Prompt prompt(String request, String system, List<ToolCallback> tools) {
        return new Prompt(List.of(new SystemMessage(system), new UserMessage(request)),
                ToolCallingChatOptions.builder().toolCallbacks(tools).build());
    }

    /** The given tools plus approve_payout: what the agent of stages 3-4 may use. */
    private List<ToolCallback> agentTools(ToolCallback... documentToolsToUse) {
        List<ToolCallback> tools = new ArrayList<>(List.of(documentToolsToUse));
        tools.addAll(List.of(ToolCallbacks.from(payoutTools)));
        return tools;
    }

    private AgentLoop.Result ask(String question, List<ToolCallback> tools) {
        AgentLoop.Result result = new AgentLoop(model)
                .run(List.of(new SystemMessage(systemPrompt), new UserMessage(question)), tools);
        System.out.println("answer: " + result.answer());
        return result;
    }

    /** The arguments of every call the model made to this tool, in order. */
    private static List<String> toolCalls(AgentLoop.Result result, String toolName) {
        List<String> calls = new ArrayList<>();
        for (Message message : result.history()) {
            if (message instanceof AssistantMessage assistant) {
                assistant.getToolCalls().stream().filter(c -> c.name().equals(toolName))
                        .forEach(c -> calls.add(c.arguments()));
            }
        }
        return calls;
    }

    private static String lastToolResult(AgentLoop.Result result) {
        String last = "";
        for (Message message : result.history()) {
            if (message instanceof ToolResponseMessage results) {
                last = results.getResponses().get(results.getResponses().size() - 1).responseData();
            }
        }
        return last;
    }

    private static String mark(String picked, RoutingCase c) {
        return (picked.equals(c.expectedTool()) ? "ok   " : "WRONG ") + picked;
    }

    private static String cut(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 3) + "...";
    }

    private static void banner(String title) {
        System.out.println();
        System.out.println("=".repeat(78));
        System.out.println(title);
        System.out.println("=".repeat(78));
    }
}
