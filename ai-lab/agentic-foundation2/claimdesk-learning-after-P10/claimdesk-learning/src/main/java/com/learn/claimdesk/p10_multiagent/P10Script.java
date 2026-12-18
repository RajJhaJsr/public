package com.learn.claimdesk.p10_multiagent;

import static com.learn.claimdesk.core.MockRule.rule;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

import com.learn.claimdesk.core.MockRule;
import com.learn.claimdesk.core.MockRule.ToolCallSpec;
import com.learn.claimdesk.p10_multiagent.Handoffs.Handoff;
import com.learn.claimdesk.p10_multiagent.Handoffs.SpawnRequest;

/**
 * The scripted "brains" of every P10 agent. Rules key on the "ROLE: name" line of each system prompt. Fixed replies
 * come from {@link P10Data}; replies written from the prompt (synthesis, follow-up, report) from {@link P10Replies}.
 * SIMULATION spots, each a visible rule:
 * <ul>
 * <li>The coordinator picks agents by keywords ("earlier claims" = one agent, "investigate" = five).</li>
 * <li>A task written as numbered steps is followed literally; nothing the steps forgot gets done.</li>
 * <li>A synthesis agent that HAS data tools uses them to re-investigate.</li>
 * <li>The synthesis agent spots one cross-agent question: prior claims found, but nobody checked their repairer.</li>
 * </ul>
 */
public final class P10Script {

    public static final String NAME = "P10Script";
    private static final String SPAWN = AgentDefinition.SPAWN_TOOL;
    private static final String SHOP_NAME = "{\"name\":\"AquaDry Restorations\"}";
    private static final String SHOP_INVOICES = "{\"shopName\":\"AquaDry Restorations\"}";
    private static final String PH = "{\"policyholderId\":\"PH-008\"}";
    private static final String LOSS_WEEK = "{\"from\":\"2026-11-20\",\"to\":\"2026-11-30\"}";
    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern NUMBERED_STEPS = Pattern.compile("(?m)^\\s*1\\. ");

    private P10Script() {
    }

    public static List<MockRule> rules() {
        List<MockRule> rules = new ArrayList<>();
        String c = "ROLE: coordinator";
        rules.add(rule("coord: final report").andSystemSays(c).whenLastToolResultFrom(SPAWN)
                .andToolResultMentions("\"agent\":\"synthesis\"").andToolResultMentions("\"gaps\":[]")
                .thenAnswerWith(P10Replies::finalReport));
        rules.add(rule("coord: re-delegate the gap").andSystemSays(c).whenLastToolResultFrom(SPAWN)
                .andToolResultMentions("\"agent\":\"synthesis\"").thenCallToolPickedBy(p -> spawn(Agents.SHOP, P10Replies.followUpTask(p))));
        rules.add(rule("coord: answer the simple question").andSystemSays(c).whenLastToolResultFrom(SPAWN)
                .andUserAsked("earlier claims").thenAnswerWith(P10Replies::simpleAnswer));
        rules.add(rule("coord: all findings to synthesis").andSystemSays(c).whenLastToolResultFrom(SPAWN)
                .thenCallToolPickedBy(p -> spawn(Agents.SYNTHESIS, Handoffs.synthesisTask(P10Replies.specialistHandoffs(p)))));
        rules.add(rule("coord: simple -> one agent (SIMULATION)").andSystemSays(c).whenLastToolResultFrom("get_claim")
                .andUserAsked("earlier claims").thenCallTool(SPAWN, spawnArgs(Agents.PRIOR, P10Data.PRIOR_TASK)));
        rules.add(rule("coord: complex -> five at once (SIMULATION)").andSystemSays(c).whenLastToolResultFrom("get_claim")
                .andUserAsked("investigate")
                .thenCallTool(SPAWN, spawnArgs(Agents.POLICY, P10Data.POLICY_TASK))
                .andCallTool(SPAWN, spawnArgs(Agents.PAYMENTS, P10Data.PAYMENTS_TASK))
                .andCallTool(SPAWN, spawnArgs(Agents.SHOP, P10Data.SHOP_TASK))
                .andCallTool(SPAWN, spawnArgs(Agents.WEATHER, P10Data.WEATHER_TASK))
                .andCallTool(SPAWN, spawnArgs(Agents.PRIOR, P10Data.PRIOR_TASK)));
        rules.add(rule("coord: read the claim first").andSystemSays(c).whenUserSays("CLM-1010")
                .thenCallTool("get_claim", "{\"claimId\":\"CLM-1010\"}"));

        String s = "ROLE: repair-shop";
        rules.add(rule("shop: follow-up answer").andSystemSays(s).whenLastToolResultFrom("list_shop_invoices")
                .andUserAsked("CLM-0788").thenAnswer(Handoffs.json(P10Data.SHOP_FOLLOW_UP)));
        rules.add(rule("shop: follow-up, read invoices").andSystemSays(s).whenUserSays("CLM-0788")
                .thenCallTool("list_shop_invoices", SHOP_INVOICES));
        rules.add(rule("shop: report step 2 only (SIMULATION)").andSystemSays(s).whenLastToolResultFrom("get_repair_shop")
                .andPromptMatches("task is numbered steps", P10Script::numberedSteps)
                .thenAnswer(Handoffs.json(P10Data.SHOP_STANDING)));
        rules.add(rule("shop: do step 1 literally (SIMULATION)").andSystemSays(s)
                .andPromptMatches("task is numbered steps", P10Script::numberedSteps)
                .thenCallTool("get_repair_shop", SHOP_NAME));
        rules.add(rule("shop: answer the goal").andSystemSays(s).whenLastToolResultFrom("list_shop_invoices")
                .thenAnswer(Handoffs.json(P10Data.SHOP)));
        rules.add(rule("shop: standing + invoices").andSystemSays(s).thenCallTool("get_repair_shop", SHOP_NAME)
                .andCallTool("list_shop_invoices", SHOP_INVOICES));

        String w = "ROLE: weather";
        rules.add(rule("weather: answer").andSystemSays(w).whenLastToolResultFrom("get_weather_events")
                .thenAnswer(Handoffs.json(P10Data.WEATHER)));
        rules.add(rule("weather: task has no date").andSystemSays(w)
                .andPromptMatches("task has no ISO date", p -> !ISO_DATE.matcher(p.getUserMessage().getText()).find())
                .thenAnswer(Handoffs.json(P10Data.WEATHER_NO_FACTS)));
        rules.add(rule("weather: look up the loss week").andSystemSays(w).thenCallTool("get_weather_events", LOSS_WEEK));

        rules.addAll(specialist(Agents.POLICY, "get_policy_history", "{\"policyId\":\"POL-H-2006\"}", P10Data.POLICY));
        rules.addAll(specialist(Agents.PAYMENTS, "list_payouts", PH, P10Data.PAYMENTS));
        rules.addAll(specialist(Agents.PRIOR, "list_prior_claims", PH, P10Data.PRIOR));

        String y = "ROLE: synthesis";
        rules.add(rule("synthesis: report after re-investigating").andSystemSays(y)
                .whenLastToolResultFrom("get_repair_shop").thenAnswerWith(P10Replies::synthesise));
        rules.add(rule("synthesis: report after verifying").andSystemSays(y).whenLastToolResultFrom("verify_fact")
                .thenAnswerWith(P10Replies::synthesise));
        rules.add(rule("synthesis: prose, nothing to verify").andSystemSays(y).whenUserSays(Handoffs.PROSE_MARKER)
                .thenAnswerWith(P10Replies::synthesise));
        rules.add(rule("synthesis: re-investigates because it can (SIMULATION)").andSystemSays(y)
                .andPromptMatches("has data tools", p -> hasTool(p, "get_repair_shop"))
                .thenCallTool("get_repair_shop", SHOP_NAME).andCallTool("list_payouts", PH)
                .andCallTool("list_prior_claims", PH));
        rules.add(rule("synthesis: verify, incl. follow-up").andSystemSays(y).whenUserSays("INV-AD-4410")
                .thenCallTool("verify_fact", verify("INV-AD-5521", "CLM-2106"))
                .andCallTool("verify_fact", verify("PAY-7310", "4471"))
                .andCallTool("verify_fact", verify("INV-AD-4410", "CLM-0912")));
        rules.add(rule("synthesis: verify the key facts").andSystemSays(y).whenUserSays(Handoffs.JSON_MARKER)
                .thenCallTool("verify_fact", verify("INV-AD-5521", "CLM-2106"))
                .andCallTool("verify_fact", verify("PAY-7310", "4471")));

        String one = "ROLE: single-investigator";
        rules.add(rule("single: report").andSystemSays(one).whenLastToolResultFrom("get_weather_events")
                .thenAnswer(P10Data.SINGLE_REPORT));
        rules.add(rule("single: weather").andSystemSays(one).whenLastToolResultFrom("list_shop_invoices")
                .thenCallTool("get_weather_events", LOSS_WEEK));
        rules.add(rule("single: answer the simple question").andSystemSays(one).whenLastToolResultFrom("list_prior_claims")
                .andUserAsked("earlier claims").thenAnswer("Yes: CLM-0788 (2023, 2,400) and CLM-0912 (2025, 3,100)."));
        rules.add(rule("single: repairer").andSystemSays(one).whenLastToolResultFrom("list_prior_claims")
                .thenCallTool("get_repair_shop", SHOP_NAME).andCallTool("list_shop_invoices", SHOP_INVOICES));
        rules.add(rule("single: policy, payments, history").andSystemSays(one).whenLastToolResultFrom("get_claim")
                .andUserAsked("investigate").thenCallTool("get_policy_history", "{\"policyId\":\"POL-H-2006\"}")
                .andCallTool("list_payouts", PH).andCallTool("list_prior_claims", PH));
        rules.add(rule("single: history only").andSystemSays(one).whenLastToolResultFrom("get_claim")
                .thenCallTool("list_prior_claims", PH));
        rules.add(rule("single: read the claim").andSystemSays(one).whenUserSays("CLM-1010")
                .thenCallTool("get_claim", "{\"claimId\":\"CLM-1010\"}"));
        return rules;
    }

    private static List<MockRule> specialist(String agent, String tool, String args, Handoff found) {
        String role = "ROLE: " + agent;
        return List.of(rule(agent + ": answer").andSystemSays(role).whenLastToolResultFrom(tool)
                        .thenAnswer(Handoffs.json(found)),
                rule(agent + ": look it up").andSystemSays(role).thenCallTool(tool, args));
    }

    private static boolean hasTool(Prompt prompt, String toolName) {
        return prompt.getOptions() instanceof ToolCallingChatOptions options && options.getToolCallbacks() != null
                && options.getToolCallbacks().stream().anyMatch(t -> t.getToolDefinition().name().equals(toolName));
    }

    private static boolean numberedSteps(Prompt prompt) {
        return NUMBERED_STEPS.matcher(prompt.getUserMessage().getText()).find();
    }

    private static ToolCallSpec spawn(String agent, String task) {
        return new ToolCallSpec(SPAWN, spawnArgs(agent, task));
    }

    private static String spawnArgs(String agent, String task) {
        return Handoffs.json(new SpawnRequest(agent, task));
    }

    private static String verify(String sourceId, String expected) {
        return "{\"sourceId\":\"" + sourceId + "\",\"expectedText\":\"" + expected + "\"}";
    }
}
