package com.example.bankagent;

import java.time.Duration;
import java.util.List;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

/**
 * Ten independent runnable increments. Each demo starts with fresh state.
 */
public final class AgentLab {
    public static final String SYSTEM = "You are a read-only banking support agent. Use the relevant tool for factual account or payment data; never invent amounts. Ask for missing identifiers.";
    public static final String BALANCE = "What is the available balance of ACC-100?";
    public static final String SEQUENTIAL = "What is the primary account balance for CUS-002?";
    public static final String MULTIPLE = "Check balance ACC-100 and payment PAY-900.";
    public static final String PAYMENT = "What is the status of PAY-900?";

    public static Prompt prompt(String question, ToolCallback... tools) {
        return new Prompt(List.of(new SystemMessage(SYSTEM), new UserMessage(question)), ToolCallingChatOptions.builder().toolCallbacks(tools).build());
    }

    public static ToolCallingManager manager() {
        return ToolCallingManager.builder().build();
    }

    public static ManualAgent.Outcome manual(StubChatModel model, String question, ManualAgent.Budget budget, ToolCallback... tools) {
        return new ManualAgent(model, manager()).run(prompt(question, tools), budget);
    }

    public static ChatResponse automatic(StubChatModel model, String question, ToolCallingManager manager, ToolCallback... tools) {
        return ChatClient.builder(model).defaultAdvisors(ToolCallingAdvisor.builder().toolCallingManager(manager).build()).build()
                .prompt().system(SYSTEM).user(question).toolCallbacks(tools).call().chatResponse();
    }

    public void run(String stage) {
        System.out.println("\n========== STAGE " + stage + " ==========");
        BankingTools bank = new BankingTools();
        ToolCallback[] tools = ToolCallbacks.from(bank);
        switch (stage) {
            case "1.1" -> {
                StubChatModel model = new StubChatModel(Scenarios::greeting);
                System.out.println("Raw ChatModel: " + model.call(prompt("Hello")).getResult().getOutput().getText());
                System.out.println("ChatClient: " + ChatClient.builder(model).build().prompt().system(SYSTEM).user("Hello").call().content());
                model.printTrace();
            }
            case "1.2" -> {
                StubChatModel model = new StubChatModel(Scenarios::greeting);
                model.call(prompt("Hello"));
                model.printTrace();
            }
            case "1.3" -> {
                for (ToolCallback t : tools) System.out.println("Registered: " + t.getToolDefinition().name());
                for (ToolCallback t : tools)
                    if (t.getToolDefinition().name().equals("get_account_balance"))
                        System.out.println("Direct callback result: " + t.call("{\"accountId\":\"ACC-100\"}"));
            }
            case "1.4" -> printDefinitions(tools);
            case "1.5" -> {
                StubChatModel model = new StubChatModel(Scenarios::balance);
                ChatResponse response = model.call(prompt(BALANCE, tools));
                model.printTrace();
                System.out.println("hasToolCalls=" + response.hasToolCalls() + "; tool executions=" + bank.invocations());
            }
            case "1.6" ->
                    runManual(new StubChatModel(Scenarios::balance), BALANCE, ManualAgent.Budget.defaults(), tools);
            case "1.7" -> {
                StubChatModel model = new StubChatModel(Scenarios::balance);
                ChatResponse response = automatic(model, BALANCE, manager(), tools);
                model.printTrace();
                System.out.println("Final: " + response.getResult().getOutput().getText());
            }
            case "1.8" -> {
                System.out.println("Dependent tool calls:");
                runManual(new StubChatModel(Scenarios::sequential), SEQUENTIAL, ManualAgent.Budget.defaults(), tools);
                System.out.println("Two independent calls in a single response:");
                runManual(new StubChatModel(Scenarios::multiple), MULTIPLE, ManualAgent.Budget.defaults(), tools);
            }
            case "1.9" -> {
                ToolCallback[] ambiguous = ToolCallbacks.from(new AmbiguousTools());
                printDefinitions(ambiguous);
                runManual(new StubChatModel(Scenarios::ambiguous), PAYMENT, ManualAgent.Budget.defaults(), ambiguous);
                printDefinitions(tools);
                runManual(new StubChatModel(Scenarios::precise), PAYMENT, ManualAgent.Budget.defaults(), tools);
                System.out.println("Prompt anti-pattern: Always use check_status whenever you see 'status'. Prefer task-specific descriptions without keyword overrides. Routing is scripted, not measured.");
            }
            case "1.10" -> {
                var tight = new ManualAgent.Budget(4, 2, Duration.ofSeconds(5));
                runManual(new StubChatModel(Scenarios::runaway), BALANCE, tight, tools);
                runManual(new StubChatModel(Scenarios::invalidTool), BALANCE, tight, tools);
                runManual(new StubChatModel(Scenarios::invalidAccount), BALANCE, tight, tools);
                runManual(new StubChatModel(Scenarios::truncated), BALANCE, tight, tools);
                runManual(new StubChatModel(Scenarios::balance), BALANCE, tight, tools);
                // Framework-native tool budget on the automatic path.
                StubChatModel automaticRunaway = new StubChatModel(Scenarios::runaway);
                var boundedManager = ToolCallingManager.builder().maxCallsPerTool(2).maxTotalToolCalls(2).build();
                ChatResponse stopped = automatic(automaticRunaway, BALANCE, boundedManager, tools);
                automaticRunaway.printTrace();
                System.out.println("Automatic stop reason: " + stopped.getResult().getMetadata().getFinishReason());
            }
            default -> throw new IllegalArgumentException("Use --stage=1.1 through --stage=1.10 or --stage=all");
        }
        System.out.println("Business tool invocations: " + bank.invocations());
    }

    private static void runManual(StubChatModel model, String question, ManualAgent.Budget budget, ToolCallback... tools) {
        var result = manual(model, question, budget, tools);
        model.printTrace();
        System.out.printf("Outcome=%s | modelCalls=%d | toolCalls=%d | %s%n", result.status(), result.modelCalls(), result.toolCalls(), result.detail());
    }

    private static void printDefinitions(ToolCallback[] tools) {
        for (ToolCallback tool : tools) {
            var d = tool.getToolDefinition();
            System.out.printf("%n%s%n%s%n%s%n", d.name(), d.description(), d.inputSchema());
        }
    }
}
