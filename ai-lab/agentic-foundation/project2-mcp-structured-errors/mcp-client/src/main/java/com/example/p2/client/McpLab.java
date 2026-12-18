package com.example.p2.client;

import com.example.p2.common.*;
import io.modelcontextprotocol.client.McpSyncClient;

import java.time.Duration;
import java.util.*;

import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class McpLab implements ApplicationRunner {
    private final McpSyncClient client;
    private final SyncMcpToolCallbackProvider provider;
    private final McpGateway gateway;

    public McpLab(List<McpSyncClient> clients, SyncMcpToolCallbackProvider provider) {
        if (clients.size() != 1) throw new IllegalStateException("This lab expects exactly one MCP server");
        this.client = clients.getFirst();
        this.provider = provider;
        this.gateway = new McpGateway(client);
    }

    @Override
    public void run(ApplicationArguments args) {
        String stage = args.containsOption("stage") ? args.getOptionValues("stage").getFirst() : "all";
        if (stage.equals("all")) for (int i = 1; i <= 10; i++) runStage("2." + i);
        else runStage(stage);
    }

    private void runStage(String stage) {
        System.out.println(" == == == == == STAGE" + stage + " == == == == == ");
        switch (stage) {
            case "2.1" -> {
                var raw = gateway.raw("PAY-100", id());
                System.out.println("Server tool response: " + raw);
                check(!Boolean.TRUE.equals(raw.isError()), "server responds");
            }
            case "2.2" -> {
                var list = client.listTools();
                System.out.println("MCP initialized; tools=" + list);
                check(!list.tools().isEmpty(), "tools available");
            }
            case "2.3" -> {
                var callbacks = provider.getToolCallbacks();
                for (var c : callbacks) System.out.println(c.getToolDefinition());
                check(callbacks.length == 1, "one callback registered");
            }
            case "2.4" -> agent(nativeCallback(), "PAY-100", false);
            case "2.5" -> {
                var raw = gateway.raw("PAY-100", id());
                System.out.println("structuredContent=" + raw.structuredContent() + "; content=" + raw.content());
                check(!McpGateway.decode(raw).isError(), "valid payload");
            }
            case "2.6" -> {
                verify("PAY-DOWN", ToolResult.Category.TRANSIENT, true);
                verify("invalid", ToolResult.Category.VALIDATION, false);
                verify("PAY-BLOCKED", ToolResult.Category.BUSINESS, false);
                verify("PAY-PRIVATE", ToolResult.Category.PERMISSION, false);
            }
            case "2.7" -> {
                var raw = gateway.raw("PAY-BLOCKED", id());
                System.out.println("wire isError=" + raw.isError() + " structuredContent=" + raw.structuredContent() + " structuredContent=" + raw.meta());
                check(Boolean.TRUE.equals(raw.isError()), "MCP error flag");
                agent(structured(1), "PAY-BLOCKED", true);
            }
            case "2.8" -> {
                retry("PAY-FLAKY", 3, 2, false);
                retry("PAY-BLOCKED", 3, 1, false);
                retry("PAY-PRIVATE", 3, 1, false);
                retry("invalid", 3, 1, false);
            }
            case "2.9" -> {
                var empty = gateway.lookup("PAY-EMPTY", id());
                var failure = gateway.lookup("PAY-DOWN", id());
                System.out.println("Empty=" + empty + "; failure=" + failure);
                check(empty.empty() && failure.isError() && !failure.empty(), "empty vs failure");
                agent(structured(1), "PAY-EMPTY", true);
            }
            case "2.10" -> {
                retry("PAY-DOWN", 3, 3, true);
                retry("PAY-FLAKY", 3, 2, false);
                agent(structured(3), "PAY-FLAKY", true);
                agent(structured(3), "PAY-DOWN", true);
            }
            default -> throw new IllegalArgumentException("Use --stage=2.1 through --stage=2.10 or --stage=all");
        }
        System.out.println("PASS " + stage);
    }

    private ToolCallback nativeCallback() {
        var tools = provider.getToolCallbacks();
        check(tools.length == 1, "expected exactly one discovered tool");
        return tools[0];
    }

    private ToolCallback structured(int attempts) {
        return new StructuredMcpCallback(nativeCallback().getToolDefinition(), gateway, new RetryPolicy(attempts, Duration.ofMillis(100)), d -> Thread.sleep(d.toMillis()));
    }

    private void agent(ToolCallback callback, String id, boolean structured) {
        var run = AgentDemo.run(callback, id, id(), structured);
        run.model().printTrace();
        System.out.println(run.outcome());
        check(run.outcome().status() == ManualAgent.Status.COMPLETED && run.outcome().modelCalls() == 2 && run.outcome().toolCalls() == 1, "completed tool loop");
        if (!structured)
            check(run.outcome().detail().contains("SETTLED"), "native MCP callback returned settlement data");
        if (structured) {
            String expected = switch (id) {
                case "PAY-FLAKY" -> "SETTLED";
                case "PAY-DOWN" -> "temporarily unavailable";
                case "PAY-BLOCKED" -> "restricted by policy";
                case "PAY-EMPTY" -> "No matching payment";
                default -> "SETTLED";
            };
            check(run.outcome().detail().contains(expected), "correct final response");
        }
    }

    private void verify(String payment, ToolResult.Category category, boolean retryable) {
        var r = gateway.lookup(payment, id());
        System.out.println(r);
        check(r.isError() && r.error().errorCategory() == category && r.error().isRetryable() == retryable, "error category");
    }

    private void retry(String payment, int max, int expected, boolean exhausted) {
        String correlation = id();
        var r = new RetryPolicy(max, Duration.ofMillis(100)).execute(() -> gateway.lookup(payment, correlation), d -> Thread.sleep(d.toMillis()));
        System.out.println(r);
        check(r.attempts().size() == expected && r.exhausted() == exhausted, "retry count / exhaustion");
        if (payment.equals("PAY-FLAKY")) check(!r.result().isError(), "recovered");
    }

    private static String id() {
        var id = UUID.randomUUID().toString();
        System.out.println("requestId= " + id);
        return id;
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new IllegalStateException("Assertion failed: " + description);
    }
}
