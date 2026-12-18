package com.learn.claimdesk.p10_multiagent;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import com.learn.claimdesk.core.Domain.Payout;
import com.learn.claimdesk.core.Domain.PolicyChange;
import com.learn.claimdesk.core.Domain.PriorClaim;
import com.learn.claimdesk.core.Domain.RepairShop;
import com.learn.claimdesk.core.Domain.ShopInvoice;
import com.learn.claimdesk.core.Domain.WeatherEvent;
import com.learn.claimdesk.core.Fixtures;

/**
 * The investigation tools: real Java over the JSON fixtures. All of them live in one class, but no agent gets all
 * of them: {@link SubagentRunner} hands each agent only the tools its definition lists.
 * Every call is counted, so a test can show WHO used which tool.
 */
public class InvestigationTools {

    /** The tools that dig in source data (everything except verify_fact). */
    public static final List<String> DATA_TOOLS = List.of("get_policy_history", "list_payouts", "get_repair_shop",
            "list_shop_invoices", "get_weather_events", "list_prior_claims");

    public record Verification(String sourceId, boolean found, boolean matches, String record) {
    }

    private final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>(); // subagents run in parallel
    private final Map<String, String> recordsById = new LinkedHashMap<>();       // for verify_fact

    public InvestigationTools() {
        Fixtures.policyChanges().forEach(r -> index(r.changeId(), r));
        Fixtures.payouts().forEach(r -> index(r.payoutId(), r));
        Fixtures.repairShops().forEach(r -> index(r.shopId(), r));
        Fixtures.shopInvoices().forEach(r -> index(r.invoiceRef(), r)); // a reused invoiceRef indexes both claims
        Fixtures.weatherEvents().forEach(r -> index(r.eventId(), r));
        Fixtures.priorClaims().forEach(r -> index(r.claimId(), r));
    }

    @Tool(name = "get_policy_history", description = "Every change to one policy, oldest first: start, cover "
            + "raised or lowered, cover added. Input: policyId, e.g. POL-H-2006.")
    public List<PolicyChange> getPolicyHistory(@ToolParam(description = "Policy id, e.g. POL-H-2006") String policyId) {
        count("get_policy_history");
        return Fixtures.policyChanges().stream().filter(c -> c.policyId().equals(policyId)).toList();
    }

    @Tool(name = "list_payouts", description = "Payments paid or requested for one policyholder, with payee and "
            + "bank account. Input: policyholderId, e.g. PH-008.")
    public List<Payout> listPayouts(@ToolParam(description = "Policyholder id, e.g. PH-008") String policyholderId) {
        count("list_payouts");
        return Fixtures.payouts().stream().filter(p -> p.policyholderId().equals(policyholderId)).toList();
    }

    @Tool(name = "get_repair_shop", description = "A repair firm's record: approved network or not, registered "
            + "since, notes. Input: the firm's exact name, e.g. AquaDry Restorations.")
    public RepairShop getRepairShop(@ToolParam(description = "Exact firm name") String name) {
        count("get_repair_shop");
        return Fixtures.repairShops().stream().filter(s -> s.name().equalsIgnoreCase(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No repair shop named '" + name + "'"));
    }

    @Tool(name = "list_shop_invoices", description = "Every invoice a repair firm sent us, with claim id, date and "
            + "total. The same invoiceRef on two claims is a red flag. Input: the firm's exact name.")
    public List<ShopInvoice> listShopInvoices(@ToolParam(description = "Exact firm name") String shopName) {
        count("list_shop_invoices");
        return Fixtures.shopInvoices().stream().filter(i -> i.shopName().equalsIgnoreCase(shopName)).toList();
    }

    @Tool(name = "get_weather_events", description = "Recorded weather events that overlap a date window. "
            + "Input: from and to as ISO dates, e.g. 2026-11-20 and 2026-11-30.")
    public List<WeatherEvent> getWeatherEvents(@ToolParam(description = "ISO start date") String from,
            @ToolParam(description = "ISO end date") String to) {
        count("get_weather_events");
        LocalDate start = LocalDate.parse(from);
        LocalDate end = LocalDate.parse(to);
        return Fixtures.weatherEvents().stream().filter(e -> !e.to().isBefore(start) && !e.from().isAfter(end)).toList();
    }

    @Tool(name = "list_prior_claims", description = "A policyholder's earlier, closed claims from the archive: "
            + "loss date, peril, amount paid. Input: policyholderId, e.g. PH-008.")
    public List<PriorClaim> listPriorClaims(@ToolParam(description = "Policyholder id") String policyholderId) {
        count("list_prior_claims");
        return Fixtures.priorClaims().stream().filter(c -> c.policyholderId().equals(policyholderId)).toList();
    }

    /** The synthesis agent's only tool: small and read-only. It checks a citation; it cannot go digging. */
    @Tool(name = "verify_fact", description = "Checks that a cited source record exists and contains a value. "
            + "Input: sourceId (e.g. PCH-502) and the exact text expected in it (e.g. 60,000).")
    public Verification verifyFact(@ToolParam(description = "Source id as cited") String sourceId,
            @ToolParam(description = "Text the record should contain") String expectedText) {
        count("verify_fact");
        String record = recordsById.get(sourceId);
        boolean matches = record != null
                && record.toLowerCase(Locale.ROOT).contains(expectedText.toLowerCase(Locale.ROOT));
        return new Verification(sourceId, record != null, matches, record);
    }

    public int callsTo(String toolName) {
        AtomicInteger n = calls.get(toolName);
        return n == null ? 0 : n.get();
    }

    private void count(String toolName) {
        calls.computeIfAbsent(toolName, k -> new AtomicInteger()).incrementAndGet();
    }

    private void index(String id, Object record) {
        recordsById.merge(id, Handoffs.json(record), (a, b) -> a + " " + b);
    }
}
