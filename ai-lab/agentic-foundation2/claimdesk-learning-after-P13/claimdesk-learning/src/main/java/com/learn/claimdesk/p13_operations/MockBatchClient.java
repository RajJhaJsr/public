package com.learn.claimdesk.p13_operations;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

import com.learn.claimdesk.core.CostCalculator;
import com.learn.claimdesk.core.FaultInjector;
import com.learn.claimdesk.core.FaultInjector.Fault;
import com.learn.claimdesk.core.FaultInjector.FaultException;
import com.learn.claimdesk.core.Tokens;

/**
 * An in-memory stand-in for a provider's batch API (like Anthropic's Message Batches): submit many requests at
 * once, each with a {@code custom_id}; poll until the batch has ended; read one result per request.
 * <ul>
 * <li>About half the price of the normal API; results within up to 24 hours (most batches finish within an hour),
 * with no speed guarantee. Here "processing" happens on the second poll.</li>
 * <li>Results come back in ANY order: match them by custom_id, never by position. (Shuffled here on purpose.)</li>
 * <li>Each request succeeds or fails on its own: {@code errored} (bad request, overloaded) or {@code expired}
 * (not processed in time). The rest of the batch is unaffected.</li>
 * <li>One request = one model call. Nobody runs tools in between, so tool loops don't belong in a batch. This mock
 * refuses requests that carry tools, to make that visible.</li>
 * </ul>
 * Faults come from the FaultInjector, target {@code batch/<custom_id>}: OVERLOADED_529 -> errored, TIMEOUT -> expired.
 * There is no SDK call here: Spring AI 2.1 has no batch API abstraction, so this is a small plain-Java version.
 */
public class MockBatchClient {

    public static final double BATCH_DISCOUNT = 0.5;
    public static final int MAX_REQUEST_TOKENS = 2500; // small on purpose, so an oversized document fails

    public record Request(String customId, Prompt prompt) {}

    public enum Type { SUCCEEDED, ERRORED, EXPIRED }

    public record Result(String customId, Type type, ChatResponse message, String error) {}

    private final ChatModel model;
    private final FaultInjector faults;
    private final Random shuffle = new Random(7);
    private final Map<String, List<Request>> submitted = new HashMap<>();
    private final Map<String, List<Result>> results = new HashMap<>();
    private final Map<String, Integer> polls = new HashMap<>();
    private double cost;
    private double fullPrice;
    private int requestsSent;

    public MockBatchClient(ChatModel model, FaultInjector faults) {
        this.model = model;
        this.faults = faults;
    }

    public String create(List<Request> requests) {
        Set<String> ids = new HashSet<>();
        for (Request r : requests) {
            if (!ids.add(r.customId())) throw new IllegalArgumentException("duplicate custom_id " + r.customId());
            if (r.prompt().getOptions() instanceof ToolCallingChatOptions t && !t.getToolCallbacks().isEmpty()) {
                throw new IllegalArgumentException(r.customId() + ": a batch request is ONE model call; nobody runs "
                        + "the tools in between. Use the normal API for tool loops.");
            }
        }
        String id = "msgbatch_mock_" + (submitted.size() + 1);
        submitted.put(id, List.copyOf(requests));
        requestsSent += requests.size();
        System.out.println("  [batch] " + id + " created with " + requests.size() + " requests");
        return id;
    }

    /** "in_progress" until the batch has been processed, then "ended". */
    public String status(String batchId) {
        int n = polls.merge(batchId, 1, Integer::sum);
        if (n == 1) return "in_progress";
        results.computeIfAbsent(batchId, this::process);
        return "ended";
    }

    public List<Result> results(String batchId) {
        if (!results.containsKey(batchId)) throw new IllegalStateException(batchId + " has not ended yet");
        return results.get(batchId);
    }

    private List<Result> process(String batchId) {
        List<Result> out = new ArrayList<>();
        for (Request r : submitted.get(batchId)) {
            if (Tokens.estimateInput(r.prompt()) > MAX_REQUEST_TOKENS) {
                out.add(new Result(r.customId(), Type.ERRORED, null, "invalid_request_error: prompt is too long"));
                continue;
            }
            try {
                faults.check("batch/" + r.customId());
            }
            catch (FaultException e) {
                out.add(e.fault() == Fault.TIMEOUT ? new Result(r.customId(), Type.EXPIRED, null, "expired: not processed in time")
                        : new Result(r.customId(), Type.ERRORED, null, "overloaded_error"));
                continue;
            }
            ChatResponse response = model.call(r.prompt());
            double price = CostCalculator.cost(response.getMetadata().getModel(), response.getMetadata().getUsage());
            fullPrice += price;
            cost += price * BATCH_DISCOUNT;
            out.add(new Result(r.customId(), Type.SUCCEEDED, response, null));
        }
        Collections.shuffle(out, shuffle);
        return out;
    }

    public double cost() {
        return cost;
    }

    /** What the same successful calls would have cost on the normal API. */
    public double fullPriceCost() {
        return fullPrice;
    }

    public int requestsSent() {
        return requestsSent;
    }
}
