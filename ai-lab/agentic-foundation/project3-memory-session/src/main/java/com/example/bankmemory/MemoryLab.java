package com.example.bankmemory;

import java.time.*;
import java.util.*;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.session.*;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.support.ToolCallbacks;
import com.example.bankmemory.core.*;

import static com.example.bankmemory.core.CaseState.*;

/**
 * All stages are independent, with unique session names so rerunning the lab is safe.
 */
public final class MemoryLab {
    private final SessionService jdbc;
    private final CheckpointStore store;
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-30T10:00:00Z"), ZoneOffset.UTC);

    public MemoryLab(SessionService jdbc, CheckpointStore store) {
        this.jdbc = jdbc;
        this.store = store;
    }

    private String id() {
        return "lab-" + UUID.randomUUID();
    }

    private Workflow flow(int v) {
        return new Workflow(store, new MockBank(v, clock), clock, Duration.ofHours(24));
    }

    private CaseState setup() throws Exception {
        var s = CaseState.create(id(), "ORD-100", "ORD-200");
        store.create(s);
        return s;
    }

    private static void say(String s) {
        System.out.println(s);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    public void run(String selected) throws Exception {
        if (!selected.equals("all") && !selected.matches("3\\.([1-9]|1[0-2])"))
            throw new IllegalArgumentException("stage must be 3.1..3.12 or all");
        for (int n = 1; n <= 12; n++)
            if (selected.equals("all") || selected.equals("3." + n)) {
                say("\n=== STAGE 3." + n + " ===");
                stage(n);
            }
    }

    private void stage(int n) throws Exception {
        var model = StubChatModel.banking();
        switch (n) {
            case 1 -> {
                var c = ChatClient.builder(model).build();
                c.prompt().user("Remember ORD-100").call().content();
                String missing = c.prompt().user("What is my reference?").call().content();
                say("Stateless: " + missing);
                check(missing.contains("UNKNOWN"), "Unexpected recall");
                var s = MemoryClients.session(model, MemoryClients.inMemory());
                String id = id();
                MemoryClients.ask(s, id, "Remember ORD-100");
                String known = MemoryClients.ask(s, id, "What is my reference?");
                say("Stateful: " + known);
                check(known.contains("ORD-100"), "Memory missing");
            }
            case 2 -> {
                List<Message> history = new ArrayList<>();
                history.add(new UserMessage("Remember ORD-100"));
                history.add(model.call(new Prompt(List.copyOf(history))).getResult().getOutput());
                history.add(new UserMessage("What is my reference?"));
                String answer = model.call(new Prompt(List.copyOf(history))).getResult().getOutput().getText();
                say("Manual history: " + answer);
                check(answer.contains("ORD-100"), "Missing history");
            }
            case 3 -> {
                var legacy = MemoryClients.legacy(model);
                String a = id();
                MemoryClients.legacyAsk(legacy, a, "Remember ORD-100");
                say("Legacy: " + MemoryClients.legacyAsk(legacy, a, "What is my reference?"));
                var service = MemoryClients.inMemory();
                var c = MemoryClients.session(model, service);
                String b = id();
                MemoryClients.ask(c, b, "Remember ORD-100");
                say("Session advisor: " + MemoryClients.ask(c, b, "What is my reference?"));
                say("Active messages=" + service.getActiveMessages(b).size());
            }
            case 4 -> {
                var c = MemoryClients.session(model, MemoryClients.inMemory());
                String a = id(), b = id();
                MemoryClients.ask(c, a, "Remember ORD-100");
                String x = MemoryClients.ask(c, b, "What is my reference?");
                say("Session B: " + x);
                check(x.contains("UNKNOWN"), "Session leak");
                say("Session A: " + MemoryClients.ask(c, a, "What is my reference?"));
            }
            case 5 -> {
                var s = setup();
                s = flow(1).run(s.id(), 6, MemoryLab::say);
                say(s.factsBlock());
                say(MemoryClients.askCase(MemoryClients.session(model, MemoryClients.inMemory()), s, "Show case facts"));
            }
            case 6 -> {
                var s = setup();
                s = flow(1).run(s.id(), 1, MemoryLab::say);
                var c = MemoryClients.session(model, MemoryClients.inMemory());
                MemoryClients.askCase(c, s, "Show case facts");
                say("Conversation turns do not advance workflow. Next=" + store.load(s.id()).issues().get("ORD-100").next());
            }
            case 7 -> {
                var bank = new MockBank(1, clock);
                var raw = bank.verbose("ORD-100");
                var trimmed = MockBank.trim(raw);
                var callbacks = ToolCallbacks.from(new BankingTools(bank));
                String verbose = Arrays.stream(callbacks).filter(t -> t.getToolDefinition().name().equals("lookup_order_verbose")).findFirst().orElseThrow().call("{\"orderId\":\"ORD-100\"}");
                var tool = Arrays.stream(callbacks).filter(t -> t.getToolDefinition().name().equals("lookup_order")).findFirst().orElseThrow();
                String compact = tool.call("{\"orderId\":\"ORD-100\"}");
                say("Fields: " + raw.size() + " -> " + trimmed.size() + "; JSON characters: " + verbose.length() + " -> " + compact.length());
                check(compact.length() < verbose.length(), "Trimming failed");
                // The native advisor runs a real tool loop; the provider decisions are scripted.
                var toolModel = StubChatModel.orderTool();
                var service = MemoryClients.inMemory();
                String sid = id();
                var c = MemoryClients.session(toolModel, service);
                say(c.prompt().user("Lookup order ORD-100").tools(tool).advisors(SessionAdvisors.session(sid)).call().content());
                check(toolModel.prompts().size() == 2, "Expected two model rounds");
                check(service.getActiveMessages(sid).stream().anyMatch(ToolResponseMessage.class::isInstance), "Tool result not persisted");
                say("Character counts are not exact token counts.");
            }
            case 8 -> {
                var service = MemoryClients.inMemory();
                var c = MemoryClients.compacting(model, service);
                var s = setup();
                s = flow(1).run(s.id(), 6, MemoryLab::say);
                String id = s.conversationId();
                MemoryClients.ask(c, id, "Remember ORD-100");
                for (int i = 0; i < 7; i++) MemoryClients.ask(c, id, "Follow-up discussion " + i);
                int active = service.getActiveMessages(id).size();
                int log = service.getEvents(id, EventFilter.all()).size();
                say("Active messages=" + active + "; full events=" + log);
                check(log > active, "No compaction observed");
                say(MemoryClients.askCase(c, s, "Show case facts"));
                check(StubChatModel.plain(model.last()).contains("1250.75"), "Facts lost");
            }
            case 9 -> {
                var s = setup();
                s = flow(1).run(s.id(), 1, MemoryLab::say);
                var c = MemoryClients.session(model, jdbc);
                MemoryClients.ask(c, s.conversationId(), "Remember ORD-100");
                say("Persistent named session=" + s.id() + "; run --command=history --session=" + s.id() + " in another JVM");
                say("Reloaded checkpoint=" + store.load(s.id()).issues().get("ORD-100").next());
            }
            case 10 -> {
                var s = setup();
                flow(1).run(s.id(), 2, MemoryLab::say);
                say("Simulated interruption after two commits; reconstruct repository and workflow");
                var reopened = new Workflow(store, new MockBank(1, clock), clock, Duration.ofHours(24));
                reopened.run(s.id(), 6, MemoryLab::say);
            }
            case 11 -> {
                var s = setup();
                s = flow(1).run(s.id(), 6, MemoryLab::say);
                var branch = flow(1).fork(s.id(), id());
                branch = flow(2).run(branch.id(), 6, MemoryLab::say);
                say("Parent=" + store.load(s.id()).issues().get("ORD-100").facts().status() + "; child=" + branch.issues().get("ORD-100").facts().status());
                check(!branch.conversationId().equals(s.conversationId()), "Shared conversation ID");
            }
            case 12 -> {
                var s = setup();
                s = flow(1).run(s.id(), 6, MemoryLab::say);
                var c = MemoryClients.session(model, jdbc);
                MemoryClients.ask(c, s.conversationId(), "Remember OLD PENDING status");
                var fresh = flow(2).run(s.id(), 6, MemoryLab::say);
                say(MemoryClients.askCase(c, fresh, "Show case facts"));
                check(!StubChatModel.plain(model.last()).contains("OLD PENDING status"), "Stale context leak");
                say("Old context retained for audit: " + s.conversationId() + "; new: " + fresh.conversationId());
            }
            default -> throw new IllegalArgumentException();
        }
    }
}
