package com.learn.claimdesk.p13_operations;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

import com.learn.claimdesk.core.CostCalculator;
import com.learn.claimdesk.core.Tokens;

import io.micrometer.common.KeyValue;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;

/**
 * Turns every model-call observation into money. Spring AI counts TOKENS ({@code gen_ai.client.token.usage}, via
 * its ChatModelMeterObservationHandler); it has no cost metric, so this handler adds one:
 * <pre>
 *   metric  claimdesk.llm.cost.usd {model, agent}   low-cardinality tags only: few distinct values
 *   ledger  one Charge per call, with the claim id  per-claim cost: millions of claims would explode a metric
 * </pre>
 * The agent and the claim are not on the model call itself: they are read from the PARENT observations
 * (claimdesk.agent, claimdesk.run), which is exactly what a trace is for.
 */
public class CostMeter implements ObservationHandler<ChatModelObservationContext> {

    public record Charge(String claim, String agent, String model, long inputTokens, long cachedTokens,
            long outputTokens, double usd, boolean failed) {}

    private final MeterRegistry meters;
    private final boolean simulateCaching;
    private final Set<String> cachedPrefixes = Collections.synchronizedSet(new HashSet<>());
    private final List<Charge> ledger = Collections.synchronizedList(new ArrayList<>());

    public CostMeter(MeterRegistry meters, boolean simulateCaching) {
        this.meters = meters;
        this.simulateCaching = simulateCaching;
    }

    @Override
    public boolean supportsContext(Observation.Context context) {
        return context instanceof ChatModelObservationContext;
    }

    @Override
    public void onStop(ChatModelObservationContext context) {
        String agent = fromParents(context, "agent");
        String claim = fromParents(context, "claim");
        String model = context.getRequest().getOptions().getModel();
        if (context.getError() != null || context.getResponse() == null) {
            // A 429/529 is not billed. (A timed-out call may have been: the provider can't know you stopped waiting.)
            meters.counter("claimdesk.llm.errors", "model", model, "agent", agent,
                    "error", context.getError() == null ? "none" : context.getError().getClass().getSimpleName()).increment();
            ledger.add(new Charge(claim, agent, model, 0, 0, 0, 0, true));
            return;
        }
        Usage usage = context.getResponse().getMetadata().getUsage();
        long in = usage.getPromptTokens(), out = usage.getCompletionTokens();
        long cached = simulateCaching ? cachedPrefix(context.getRequest(), model) : 0;
        CostCalculator.Price price = CostCalculator.priceOf(model);
        // SIMULATION of prompt caching prices: a cache READ costs 0.1x input, the first WRITE 1.25x (5-minute TTL).
        long written = simulateCaching && cached < 0 ? -cached : 0;
        long read = Math.max(cached, 0);
        double usd = ((in - read - written) + read * 0.1 + written * 1.25) * price.inputPerMTok() / 1_000_000
                + out * price.outputPerMTok() / 1_000_000;
        meters.counter("claimdesk.llm.cost.usd", "model", model, "agent", agent).increment(usd);
        ledger.add(new Charge(claim, agent, model, in, read, out, usd, false));
    }

    /**
     * SIMULATION: the cacheable prefix is the tool definitions + the system prompt (the API renders tools, then
     * system, then messages). The cache is per model and matches EXACT prefixes only.
     * @return tokens read from cache (positive), tokens written to it (negative), or 0 (too short to cache)
     */
    private long cachedPrefix(Prompt prompt, String model) {
        String system = prompt.getSystemMessage().getText();
        long tokens = Tokens.estimate(system);
        if (tokens < 512) return 0; // below the minimum cacheable length nothing is cached (512 on current models)
        String tools = prompt.getOptions() instanceof ToolCallingChatOptions t && t.getToolCallbacks() != null
                ? t.getToolCallbacks().stream().map(cb -> cb.getToolDefinition().name()).toList().toString() : "[]";
        return cachedPrefixes.add(model + "|" + tools + "|" + system) ? -tokens : tokens;
    }

    private static String fromParents(Observation.ContextView context, String key) {
        for (Observation.ContextView c = context; c != null;
                c = c.getParentObservation() == null ? null : c.getParentObservation().getContextView()) {
            KeyValue low = c.getLowCardinalityKeyValue(key);
            if (low != null) return low.getValue();
            KeyValue high = c.getHighCardinalityKeyValue(key);
            if (high != null) return high.getValue();
        }
        return "none";
    }

    public List<Charge> ledger() {
        return List.copyOf(ledger);
    }

    public double spentOn(String claim) {
        return ledger().stream().filter(c -> c.claim().equals(claim)).mapToDouble(Charge::usd).sum();
    }

    public double total() {
        return ledger().stream().mapToDouble(Charge::usd).sum();
    }

    public Map<String, Double> byClaim() {
        Map<String, Double> sums = new TreeMap<>();
        ledger().forEach(c -> sums.merge(c.claim(), c.usd(), Double::sum));
        return sums;
    }

    /**
     * Stops a run BEFORE the call that could take it over its limit: spent so far + the worst case of the next
     * call (its input tokens + max_tokens of output). An advisor at order 0 sits inside the tool loop, so every
     * round trip is checked, not just the first.
     */
    public record BudgetGuard(CostMeter meter, String claim, double limitUsd) implements CallAdvisor {

        @Override
        public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
            Prompt prompt = request.prompt();
            Integer max = prompt.getOptions().getMaxTokens();
            double worstCase = CostCalculator.cost(prompt.getOptions().getModel(), Tokens.estimateInput(prompt),
                    max == null ? 1024 : max);
            double spent = meter.spentOn(claim);
            if (spent + worstCase > limitUsd) {
                throw new BudgetExceededException(String.format(java.util.Locale.ROOT,
                        "budget for %s: spent $%.5f + next call up to $%.5f > limit $%.5f", claim, spent, worstCase, limitUsd));
            }
            return chain.nextCall(request);
        }

        @Override
        public String getName() {
            return "BudgetGuard";
        }

        @Override
        public int getOrder() {
            return 0;
        }
    }

    public static class BudgetExceededException extends RuntimeException {
        public BudgetExceededException(String message) {
            super(message);
        }
    }
}
