package com.learn.claimdesk.p08_workflows;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;

import com.learn.claimdesk.core.Domain.ClosedDecision;
import com.learn.claimdesk.core.Domain.WeatherEvent;
import com.learn.claimdesk.core.Fixtures;
import com.learn.claimdesk.p08_workflows.Findings.Plan;

/**
 * Dynamic decomposition for an OPEN question ("why did water-damage payouts spike?"), where nobody can fix the
 * steps in advance. Loop: show the model what data exists and what has been learned so far; it returns a
 * prioritised plan; code runs the top step; repeat until the model gives an answer. The plan can change after
 * every step: that is the difference from {@link ReviewChain}. (P10 turns the steps into subagents.)
 */
public class DynamicPlanner {

    /** Every round the planner was asked: the plan it returned and the step code ran next. */
    public record Round(int number, Plan plan, String stepRun, String stepResult) {
    }

    public record Investigation(String answer, List<Round> rounds) {
    }

    private static final int MAX_ROUNDS = 6; // a safety net that raises an error, not the normal way to stop

    private final ChatModel model;
    private final List<ClosedDecision> decisions;
    private final List<WeatherEvent> weather;
    private final Map<String, Supplier<String>> probes = new LinkedHashMap<>();

    public DynamicPlanner(ChatModel model, List<ClosedDecision> decisions, List<WeatherEvent> weather) {
        this.model = model;
        this.decisions = decisions;
        this.weather = weather;
        // The "map of what exists": plain Java queries over the data. The model only chooses which to run.
        probes.put("payouts_by_month", this::payoutsByMonth);
        probes.put("weather_events", this::weatherEvents);
        probes.put("repair_shop_share", this::repairShopShare);
        probes.put("duplicate_invoices", this::duplicateInvoices);
    }

    public DynamicPlanner(ChatModel model) {
        this(model, Fixtures.closedDecisions(), Fixtures.weatherEvents());
    }

    public Investigation investigate(String question) {
        List<String> learned = new ArrayList<>();
        List<Round> rounds = new ArrayList<>();
        for (int round = 1; round <= MAX_ROUNDS; round++) {
            Plan plan = askPlanner(question, learned);
            if (plan.nextSteps().isEmpty()) {
                rounds.add(new Round(round, plan, null, null));
                return new Investigation(plan.answer(), rounds);
            }
            String step = plan.nextSteps().get(0); // highest priority first; the rest may change next round
            Supplier<String> probe = probes.get(step);
            String result = probe == null ? "unknown step '" + step + "'; choose from " + probes.keySet() : probe.get();
            learned.add(step + " -> " + result);
            rounds.add(new Round(round, plan, step, result));
        }
        throw new IllegalStateException("No answer after " + MAX_ROUNDS + " rounds. Learned so far: " + learned);
    }

    private Plan askPlanner(String question, List<String> learned) {
        String system = "ROLE: planner\nYou investigate questions about closed claims. First map what data exists, "
                + "then make a prioritised plan of steps (highest impact first), then adapt the plan to what each step "
                + "shows. Give an answer only when the evidence explains the question; then return no steps.";
        String user = "Question: " + question + "\nAvailable steps: " + probes.keySet()
                + "\nLearned so far:\n" + (learned.isEmpty() ? "(nothing yet)" : String.join("\n", learned));
        return ChatClient.create(model).prompt().system(system).user(user).call().entity(Plan.class);
    }

    // ------------------------------------------------------------------ probes (real code over the fixtures)

    private String payoutsByMonth() {
        Map<YearMonth, BigDecimal> totals = new TreeMap<>();
        for (ClosedDecision d : waterClaims()) {
            totals.merge(YearMonth.from(d.lossDate()), d.paidAmount(), BigDecimal::add);
        }
        return "escape-of-water paid by loss month " + totals;
    }

    private String weatherEvents() {
        List<String> lines = new ArrayList<>();
        weather.forEach(w -> lines.add(w.kind() + " " + w.from() + ".." + w.to() + " (" + w.detail() + ")"));
        return String.join("; ", lines);
    }

    private String repairShopShare() {
        Map<String, Integer> counts = new TreeMap<>();
        waterClaims().forEach(d -> counts.merge(d.repairShop(), 1, Integer::sum));
        return "escape-of-water claims per repair shop " + counts;
    }

    private String duplicateInvoices() {
        Map<String, List<String>> byInvoice = new TreeMap<>();
        decisions.forEach(d -> byInvoice.computeIfAbsent(d.invoiceRef(), k -> new ArrayList<>()).add(d.claimId()));
        List<String> duplicates = new ArrayList<>();
        byInvoice.forEach((invoice, claims) -> {
            if (claims.size() > 1) {
                duplicates.add(invoice + " on " + claims);
            }
        });
        return duplicates.isEmpty() ? "no invoice used twice" : "invoice used on more than one claim: " + duplicates;
    }

    private List<ClosedDecision> waterClaims() {
        return decisions.stream().filter(d -> d.peril().equals("ESCAPE_OF_WATER") && d.outcome().equals("PAID")).toList();
    }
}
