package com.learn.claimdesk.p10_multiagent;

import java.time.LocalDate;
import java.util.List;

import com.learn.claimdesk.p10_multiagent.Handoffs.Finding;
import com.learn.claimdesk.p10_multiagent.Handoffs.Handoff;
import com.learn.claimdesk.p10_multiagent.Handoffs.Source;

/**
 * The scripted content for P10: the tasks the mock coordinator writes, and what each mock subagent reports after
 * its tools ran. Every source id here exists in the fixtures, so verify_fact can check it.
 */
public final class P10Data {

    private P10Data() {
    }

    // ------------------------------------------------------------------ tasks: goal + facts + scope + quality bar

    static final String FACTS = "Facts: claim CLM-1010, policyholder PH-008 (Owen Price), policy POL-H-2006, "
            + "HOME, burst pipe in the loft, loss date 2026-11-27, reported 2026-12-01, claimed 18,400, "
            + "repairer AquaDry Restorations (invoice INV-AD-5634), postcode BS3 4LP.\n";
    private static final String BAR = "Quality bar: every finding cites its record id, system and date. "
            + "Say so if nothing stands out.";

    public static final String POLICY_TASK = "Goal: find anything in the policy's history that changes how we read "
            + "this claim.\n" + FACTS + "Scope: policy changes only; payments, repairer, weather and earlier claims "
            + "are covered by other agents.\n" + BAR;
    public static final String PAYMENTS_TASK = "Goal: find anything unusual in payments for this policyholder.\n"
            + FACTS + "Scope: payouts and payment requests only.\n" + BAR;
    public static final String SHOP_TASK = "Goal: decide whether invoices from this repairer can be trusted for "
            + "this claim.\n" + FACTS + "Scope: the repairer and its invoices; not the customer's history.\n" + BAR;
    public static final String WEATHER_TASK = "Goal: check whether recorded weather fits the stated cause.\n" + FACTS
            + "Scope: weather only.\n" + BAR;
    public static final String PRIOR_TASK = "Goal: list the policyholder's earlier claims and anything they have in "
            + "common with this one.\n" + FACTS + "Scope: the claims archive only.\n" + BAR;

    /** Stage 1: what a coordinator writes when it forgets that the subagent cannot see its conversation. */
    public static final String THIN_WEATHER_TASK = "Check the weather for this claim.";

    /** Stage 4: the same repairer job as orders. The agent does exactly this, and nothing the steps forgot. */
    public static final String SHOP_STEPS_TASK = """
            1. Call get_repair_shop for AquaDry Restorations.
            2. Report whether it is on the approved network.""";

    // ------------------------------------------------------------------ what each subagent finds (after its tools)

    static final Handoff POLICY = handoff(Agents.POLICY, "policy changes for POL-H-2006", finding(
            "Contents cover was raised from 30,000 to 60,000 and accidental damage added on 2026-11-10, 17 days "
                    + "before the loss", "PCH-502", "policy-admin", "2026-11-10"));

    static final Handoff PAYMENTS = handoff(Agents.PAYMENTS, "payouts for PH-008",
            finding("The 18,400 payment for CLM-1010 is requested to a bank account added on 2026-12-01, "
                    + "four days after the loss", "PAY-7310", "payments", "2026-12-02"),
            finding("Earlier payouts went to the account ending 1187", "PAY-7001", "payments", "2025-02-14"));

    /** Stage 4: the step-by-step task gets exactly what it asked for. */
    static final Handoff SHOP_STANDING = handoff(Agents.SHOP, "repairer standing", finding(
            "AquaDry Restorations is not on the approved repair network", "RS-01", "supplier-register", "2022-05-03"));

    static final Handoff SHOP = handoff(Agents.SHOP, "repairer standing and invoices",
            SHOP_STANDING.findings().get(0),
            finding("Invoice INV-AD-5521 (4,800) was billed on two different claims, CLM-2102 and CLM-2106",
                    "INV-AD-5521", "invoices", "2026-12-01"));

    static final Handoff WEATHER = handoff(Agents.WEATHER, "weather 2026-11-20 to 2026-11-30", finding(
            "Cold snap WX-2611-B (25 Nov to 4 Dec, national) came with a burst-pipe warning: consistent with "
                    + "the stated cause", "WX-2611-B", "met-office-feed", "2026-11-25"));

    static final Handoff WEATHER_NO_FACTS = new Handoff(Agents.WEATHER, "none", List.of(), List.of(
            "The task gives no loss date and no location, and I cannot see the claim. Send both."));

    static final Handoff PRIOR = handoff(Agents.PRIOR, "claims archive for PH-008",
            finding("Earlier escape-of-water claim CLM-0788, paid 2,400", "CLM-0788", "claims-archive", "2023-12-11"),
            finding("Earlier escape-of-water claim CLM-0912, paid 3,100", "CLM-0912", "claims-archive", "2025-01-20"));

    /** Stage 4: the answer to the coordinator's targeted follow-up. */
    static final Handoff SHOP_FOLLOW_UP = handoff(Agents.SHOP, "AquaDry invoices on PH-008's earlier claims",
            finding("AquaDry Restorations also repaired CLM-0788 (invoice INV-AD-3102)", "INV-AD-3102", "invoices",
                    "2023-12-20"),
            finding("AquaDry Restorations also repaired CLM-0912 (invoice INV-AD-4410)", "INV-AD-4410", "invoices",
                    "2025-01-29"));

    /** Stage 5: the single agent's answer, written in one context that holds every raw tool result. */
    static final String SINGLE_REPORT = """
            CLM-1010 looks suspicious. Contents cover raised 17 days before the loss (PCH-502); payment requested
            to a bank account added after the loss (PAY-7310); AquaDry is off-network and reused invoice INV-AD-5521;
            AquaDry also repaired both earlier water claims (INV-AD-3102, INV-AD-4410). The cold snap (WX-2611-B)
            fits the stated cause. Refer to the counter-fraud team; hold PAY-7310.""";

    private static Handoff handoff(String agent, String scope, Finding... findings) {
        return new Handoff(agent, scope, List.of(findings), List.of());
    }

    private static Finding finding(String statement, String sourceId, String system, String date) {
        return new Finding(statement, new Source(sourceId, system, LocalDate.parse(date)));
    }
}
