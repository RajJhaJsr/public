package com.learn.claimdesk.p13_operations;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.ai.chat.client.advisor.observation.AdvisorObservationContext;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.tool.observation.ToolCallingObservationContext;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;

/**
 * An {@link ObservationHandler} that keeps every observation with its parent and prints them as a tree.
 * Spring AI already emits the observations: the ChatClient call ({@code spring.ai.chat.client}), each advisor
 * ({@code spring.ai.advisor}), each tool call ({@code spring.ai.tool}) and each model call
 * ({@code gen_ai.client.operation}). We add two of our own: {@code claimdesk.run} and {@code claimdesk.agent}.
 * <p>
 * In production a tracing bridge (Micrometer Tracing + OpenTelemetry) turns the same observations into spans and
 * sends them to a backend. Printing them shows what that backend would draw.
 */
public class TraceTreePrinter implements ObservationHandler<Observation.Context> {

    private static final class Node {
        final Observation.Context context;
        final long startNanos = System.nanoTime();
        volatile long endNanos;
        final String thread = Thread.currentThread().isVirtual() ? "virtual" : Thread.currentThread().getName();
        final List<Node> children = new CopyOnWriteArrayList<>();

        Node(Observation.Context context) {
            this.context = context;
        }
    }

    // Identity: two contexts are never "equal", each observation is its own node. Synchronized: subagents run in parallel.
    private final Map<Observation.ContextView, Node> nodes = Collections.synchronizedMap(new IdentityHashMap<>());
    private final List<Node> roots = new CopyOnWriteArrayList<>();

    @Override
    public boolean supportsContext(Observation.Context context) {
        return true;
    }

    @Override
    public void onStart(Observation.Context context) {
        Node node = new Node(context);
        nodes.put(context, node);
        // The parent is the observation that was CURRENT when this one was created (a thread-local scope), or the
        // one set with parentObservation(..). A new thread has no current observation: see ClaimOpsRun.agent.
        Node parent = context.getParentObservation() == null ? null : nodes.get(context.getParentObservation().getContextView());
        (parent == null ? roots : parent.children).add(node);
    }

    @Override
    public void onStop(Observation.Context context) {
        Node node = nodes.get(context);
        if (node != null) node.endNanos = System.nanoTime();
    }

    public List<String> lines() {
        List<String> out = new ArrayList<>();
        roots.forEach(root -> render(root, "", "", out));
        return out;
    }

    public void print() {
        lines().forEach(line -> System.out.println("  " + line));
    }

    /** How many observations with this name were recorded, e.g. "gen_ai.client.operation". */
    public long count(String name) {
        return nodes.keySet().stream().filter(c -> c.getName().equals(name)).count();
    }

    public int roots() {
        return roots.size();
    }

    private void render(Node node, String lead, String childLead, List<String> out) {
        out.add(lead + label(node));
        for (int i = 0; i < node.children.size(); i++) {
            boolean last = i == node.children.size() - 1;
            render(node.children.get(i), childLead + (last ? "`- " : "+- "), childLead + (last ? "   " : "|  "), out);
        }
    }

    private static String label(Node node) {
        Observation.Context c = node.context;
        StringBuilder sb = new StringBuilder(c.getName());
        if (c instanceof ChatModelObservationContext model) {
            sb.append(" [").append(model.getRequest().getOptions().getModel()).append("]");
            ChatResponse response = model.getResponse();
            if (response != null) {
                sb.append(" in=").append(response.getMetadata().getUsage().getPromptTokens())
                        .append(" out=").append(response.getMetadata().getUsage().getCompletionTokens());
            }
        }
        else if (c instanceof ToolCallingObservationContext tool) {
            sb.append(" [").append(tool.getToolDefinition().name()).append("]");
        }
        else if (c instanceof AdvisorObservationContext advisor) {
            sb.append(" [").append(advisor.getAdvisorName()).append("]");
        }
        for (KeyValue kv : c.getLowCardinalityKeyValues()) {
            if (kv.getKey().equals("agent")) sb.append(" agent=").append(kv.getValue());
        }
        for (KeyValue kv : c.getHighCardinalityKeyValues()) {
            if (kv.getKey().equals("claim")) sb.append(" claim=").append(kv.getValue());
        }
        if (c.getError() != null) sb.append(" ERROR ").append(c.getError().getClass().getSimpleName());
        long ms = node.endNanos == 0 ? -1 : (node.endNanos - node.startNanos) / 1_000_000;
        sb.append(String.format(Locale.ROOT, "  %d ms", ms));
        if (c.getName().equals("claimdesk.agent")) sb.append(" (").append(node.thread).append(" thread)");
        return sb.toString();
    }
}
