package com.learn.claimdesk.p11_reliability;

import static com.learn.claimdesk.core.MockRule.rule;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;

import com.learn.claimdesk.core.MockRule;
import com.learn.claimdesk.core.MockRule.ToolCallSpec;
import com.learn.claimdesk.p03_tooldesign.ToolResult;
import com.learn.claimdesk.p10_multiagent.Handoffs.Source;
import com.learn.claimdesk.p11_reliability.InvoiceArchive.Page;
import com.learn.claimdesk.p11_reliability.InvoiceArchive.ShopRecord;
import com.learn.claimdesk.p11_reliability.Results.Finding;
import com.learn.claimdesk.p11_reliability.Results.SubagentError;
import com.learn.claimdesk.p11_reliability.Results.SubagentResult;

/**
 * The scripted "brains" of the P11 subagents. Their reports are WRITTEN FROM THE TOOL RESULTS in the prompt, like a
 * real model's would be: nothing about the archive is hard-coded here. SIMULATION spots:
 * <ul>
 * <li>A scanner whose source still fails after retries reports partial results + a structured error, because its
 * prompt says so. A real model usually follows that instruction; the code around it does not rely on it.</li>
 * <li>The shop agent reports both registers' values and picks none, as its prompt asks.</li>
 * <li>The theory testers answer from the forked session's history with fixed verdicts.</li>
 * </ul>
 */
public final class P11Script {

    public static final String NAME = "P11Script";
    public static final String THEORY_A = "Theory A: AquaDry reuses invoice numbers on purpose. Does the evidence support it?";
    public static final String THEORY_B = "Theory B: AquaDry's billing system repeats numbers by mistake. Does the evidence support it?";
    public static final String VERDICT_A = "SUPPORTED so far: each reused number sits on two claims months apart, "
            + "e.g. INV-AD-7042 on CLM-5042 and CLM-5317. Next: compare those claims' policyholders and payees.";
    public static final String VERDICT_B = "NOT SUPPORTED: a billing glitch repeats numbers within days; these pairs "
            + "are months apart and every other AquaDry number is unique. Next: ask AquaDry for its invoice register.";

    private static final String SCAN = "scan_invoices";
    private static final String SHOP = "get_shop_record";
    private static final Pattern BATCH = Pattern.compile("batch (B\\d)");

    /** The arguments of a scan_invoices call, read back from the model's own tool call. */
    public record ScanArgs(String batchId, int page) {
    }

    private P11Script() {
    }

    public static List<MockRule> rules() {
        List<MockRule> rules = new ArrayList<>();
        String scanner = "ROLE: invoice-scanner";
        rules.add(rule("scanner: still failing after retries -> partial + error (SIMULATION)").andSystemSays(scanner)
                .whenLastToolResultFrom(SCAN).andToolResultMentions("\"isError\":true")
                .thenAnswerWith(P11Script::partialReport));
        rules.add(rule("scanner: next page").andSystemSays(scanner).whenLastToolResultFrom(SCAN)
                .andPromptMatches("the page has a nextPage", p -> last(pages(p)).nextPage() != null)
                .thenCallToolPickedBy(p -> scan(last(pages(p)).batchId(), last(pages(p)).nextPage())));
        rules.add(rule("scanner: batch done -> report").andSystemSays(scanner).whenLastToolResultFrom(SCAN)
                .thenAnswerWith(p -> report(last(pages(p)).batchId(), pages(p), null)));
        rules.add(rule("scanner: first page").andSystemSays(scanner).whenUserSays("Scan batch")
                .thenCallToolPickedBy(p -> scan(batchIn(p), 1)));

        String shop = "ROLE: shop-register";
        rules.add(rule("shop: report both registers, pick none (SIMULATION)").andSystemSays(shop)
                .whenLastToolResultFrom(SHOP).thenAnswerWith(P11Script::shopReport));
        rules.add(rule("shop: ask both registers at once").andSystemSays(shop)
                .thenCallTool(SHOP, shopArgs(InvoiceArchive.SUPPLIER_REGISTER))
                .andCallTool(SHOP, shopArgs(InvoiceArchive.COMPANIES_REGISTRY)));

        String theory = "ROLE: theory-tester";
        rules.add(rule("theory A, from the forked history (SIMULATION)").andSystemSays(theory).whenUserSays("Theory A")
                .andHistoryMentions(InvoiceArchive.DUPLICATE_REF).thenAnswer(VERDICT_A));
        rules.add(rule("theory B, from the forked history (SIMULATION)").andSystemSays(theory).whenUserSays("Theory B")
                .andHistoryMentions(InvoiceArchive.DUPLICATE_REF).thenAnswer(VERDICT_B));
        return rules;
    }

    // ------------------------------------------------------------------ replies written from the tool results

    /** The pages that came back, the last one failed: report what was read AND what was not. */
    private static String partialReport(Prompt prompt) {
        ToolResult failure = Results.JSON.readValue(lastToolData(prompt), ToolResult.class);
        ScanArgs failed = lastScanCall(prompt);
        List<String> attempted = ((List<?>) failure.data()).stream().map(String::valueOf).toList();
        SubagentError error = new SubagentError("SOURCE_UNAVAILABLE",
                "invoices-db/" + failed.batchId() + "/page-" + failed.page(), attempted,
                InvoiceArchive.claimRange(failed.batchId(), failed.page(), InvoiceArchive.PAGES),
                List.of(failure.nextStep()));
        return report(failed.batchId(), pages(prompt), error);
    }

    private static String report(String batchId, List<Page> pages, SubagentError error) {
        List<Finding> findings = new ArrayList<>();
        int checked = 0;
        for (Page page : pages) {
            checked += page.invoices().size(); // count what was READ, not what was asked for
            page.flags().forEach(f -> findings.add(new Finding(f.claimId(), f.pattern(), f.detail(), f.shop(),
                    f.total(), new Source(f.invoiceRef(), "invoices-db", f.issuedOn()))));
        }
        return Results.JSON.writeValueAsString(new SubagentResult(ResilientSubagent.SCANNER.name(),
                ResilientSubagent.scope(batchId), checked, InvoiceArchive.BATCH_SIZE, findings, error));
    }

    private static String shopReport(Prompt prompt) {
        List<Finding> findings = new ArrayList<>();
        String shop = null;
        for (String data : toolData(prompt, SHOP)) {
            ShopRecord r = Results.JSON.readValue(data, ShopRecord.class);
            shop = r.shop();
            findings.add(new Finding(r.shop(), "trading status", r.tradingStatus(), r.shop(), null,
                    new Source(r.recordId(), r.system(), r.statusAsOf())));
            findings.add(new Finding(r.shop(), "registered address", r.address(), r.shop(), null,
                    new Source(r.recordId(), r.system(), r.addressAsOf())));
        }
        return Results.JSON.writeValueAsString(new SubagentResult(ResilientSubagent.SHOP_CHECKER.name(), shop,
                findings.size() / 2, 2, findings, null));
    }

    // ------------------------------------------------------------------ reading the prompt

    private static List<Page> pages(Prompt prompt) {
        return toolData(prompt, SCAN).stream().filter(d -> !d.contains("\"isError\""))
                .map(d -> Results.JSON.readValue(d, Page.class)).toList();
    }

    private static List<String> toolData(Prompt prompt, String toolName) {
        List<String> data = new ArrayList<>();
        for (Message message : prompt.getInstructions()) {
            if (message instanceof ToolResponseMessage results) {
                results.getResponses().stream().filter(r -> r.name().equals(toolName))
                        .forEach(r -> data.add(r.responseData()));
            }
        }
        return data;
    }

    private static String lastToolData(Prompt prompt) {
        return last(toolData(prompt, SCAN));
    }

    private static ScanArgs lastScanCall(Prompt prompt) {
        ScanArgs args = null;
        for (Message message : prompt.getInstructions()) {
            if (message instanceof AssistantMessage assistant && !assistant.getToolCalls().isEmpty()) {
                args = Results.JSON.readValue(assistant.getToolCalls().get(0).arguments(), ScanArgs.class);
            }
        }
        return args;
    }

    private static String batchIn(Prompt prompt) {
        Matcher m = BATCH.matcher(prompt.getUserMessage().getText());
        if (!m.find()) {
            throw new IllegalStateException("The task names no batch: " + prompt.getUserMessage().getText());
        }
        return m.group(1);
    }

    private static ToolCallSpec scan(String batchId, int page) {
        return new ToolCallSpec(SCAN, Results.JSON.writeValueAsString(new ScanArgs(batchId, page)));
    }

    private static String shopArgs(String system) {
        return "{\"system\":\"" + system + "\",\"shopName\":\"" + InvoiceArchive.AQUADRY + "\"}";
    }

    private static <T> T last(List<T> list) {
        return list.get(list.size() - 1);
    }
}
