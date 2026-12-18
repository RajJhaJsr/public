package com.example.review.core;

import java.util.*;

import static com.example.review.core.Domain.*;

/**
 * Deterministic procurement-case oracle. NOT a real business evaluator or LLM.
 */
public class ScriptedModel implements ReviewModel {
    @Override
    public String summarize(String context) {
        return "Procurement case summary: " + context.lines().count() + " input lines; reconcile the vendor quote, business constraints, and finance assumptions.";
    }

    @Override
    public Routing route(String request) {
        String q = request.toLowerCase(Locale.ROOT);
        return new Routing(q.contains("financial") || q.contains("cost") || q.contains("budget") ? Route.FINANCIAL : q.contains("strategic") ? Route.STRATEGIC : Route.FULL);
    }

    @Override
    public Findings local(BusinessDocument s, Criteria criteria) {
        var out = new ArrayList<Finding>();
        switch (s.name()) {
            case "BusinessCase.md" -> {
                // Deliberately wrong candidate: the named executive sponsor is present in the evidence.
                out.add(new Finding("F-OWNER", Category.ASSUMPTION, Severity.LOW, s.evidence("Executive sponsor: VP Customer Operations."), List.of(), "The business case does not name an accountable executive sponsor", "Decision ownership may be unclear", "Name the accountable sponsor", "MISSING_OWNER", .96));
                out.add(new Finding("F-PRESENTATION", Category.PRESENTATION, Severity.LOW, s.evidence("Business objective: automate routine customer support inquiries while preserving service quality."), List.of(), "The objective wording could be shorter", "No measurable decision impact demonstrated", "Rewrite the objective heading", "WORDING_PREFERENCE", .91));
            }
            case "VendorProposal.md" ->
                    out.add(new Finding("F-QUOTE", Category.FINANCIAL, Severity.HIGH, s.evidence("Quoted year-one total: $170,000."), List.of(s.evidence("Year 1 subscription fee: $110,000."), s.evidence("Implementation and training fee: $55,000."), s.evidence("Historical data migration fee: $20,000.")), "The quoted year-one total does not match the itemized fees", "Itemized fees total $185,000, which is $15,000 above the quoted total", "Correct the quote and confirm the complete first-year price", "QUOTE_ARITHMETIC", .98));
            case "FinanceModel.md" ->
                    out.add(new Finding("F-NET", Category.FINANCIAL, Severity.HIGH, s.evidence("Year-one net benefit: $240,000."), List.of(s.evidence("Expected annual gross savings at steady state: $240,000."), s.evidence("Year-one program costs used in the model: $185,000.")), "The model reports gross savings as net benefit without subtracting program costs", "Under the stated full-year assumption, year-one net benefit is $55,000, not $240,000", "Recalculate net benefit as savings minus program costs and document the timing assumption", "NET_BENEFIT_ARITHMETIC", .94));
            default -> {
            }
        }
        return new Findings(out.stream().filter(criteria::allowed).toList());
    }

    @Override
    public Findings integration(List<BusinessDocument> sources, Criteria criteria) {
        var by = new HashMap<String, BusinessDocument>();
        sources.forEach(s -> by.put(s.name(), s));
        var proposal = by.get("VendorProposal.md");
        var finance = by.get("FinanceModel.md");
        var businessCase = by.get("BusinessCase.md");
        var findings = new ArrayList<Finding>();
        if (proposal != null && finance != null && criteria.enabled().contains(Category.FINANCIAL))
            findings.add(new Finding("F-RENEWAL", Category.FINANCIAL, Severity.HIGH, proposal.evidence("Renewal subscription fee: $132,000 per year in years two and three."), List.of(finance.evidence("Subscription assumption: $110,000 in each of years one, two, and three."), finance.evidence("Three-year subscription budget: $330,000.")), "The three-year model assumes the year-one subscription price continues through renewal", "The proposal's renewal price raises the three-year subscription total by $44,000, from $330,000 to $374,000", "Update the finance model to use the renewal price and recalculate the three-year case", "RENEWAL_PRICE_MISMATCH", .86));
        if (proposal != null && businessCase != null && criteria.enabled().contains(Category.FINANCIAL)) {
            findings.add(new Finding("F-BUDGET", Category.FINANCIAL, Severity.HIGH, businessCase.evidence("First-year approved budget ceiling: $180,000."), List.of(proposal.evidence("Year 1 subscription fee: $110,000."), proposal.evidence("Implementation and training fee: $55,000."), proposal.evidence("Historical data migration fee: $20,000.")), "The itemized first-year cost exceeds the approved budget ceiling", "The proposal totals $185,000, which is $5,000 above the $180,000 limit", "Negotiate a lower first-year price or obtain explicit budget approval before proceeding", "BUDGET_CEILING_EXCEEDED", .98));
        }
        if (proposal != null && businessCase != null && criteria.enabled().contains(Category.STRATEGIC_FIT))
            findings.addAll(outcomeGap(proposal, businessCase).findings());
        return new Findings(findings);
    }

    private Findings outcomeGap(BusinessDocument proposal, BusinessDocument businessCase) {
        return new Findings(List.of(new Finding("F-OUTCOME", Category.STRATEGIC_FIT, Severity.HIGH, proposal.evidence("Year-one automation target: 22% of eligible inquiries; 30% is projected by month 18."), List.of(businessCase.evidence("Success measure: automate at least 30% of eligible inquiries in year one while maintaining CSAT of 4.5/5 or higher.")), "The proposal does not meet the year-one automation target in the business case", "The stated year-one target is 22%, eight percentage points below the required 30%", "Ask the vendor for a year-one plan that meets the target or revise the business case before approval", "OUTCOME_TARGET_GAP", .96)));
    }

    @Override
    public Verdict verify(Finding f, List<BusinessDocument> sources, Criteria criteria) {
        var names = sources.stream().map(BusinessDocument::name).toList();
        if (!names.contains(f.evidence().file()))
            return new Verdict(Disposition.UNCERTAIN, .1, "Primary source absent");
        return switch (f.detectedPattern()) {
            case "QUOTE_ARITHMETIC" ->
                    new Verdict(Disposition.CONFIRMED, .98, "The itemized first-year fees sum to $185,000, not the quoted $170,000");
            case "NET_BENEFIT_ARITHMETIC" ->
                    new Verdict(Disposition.CONFIRMED, .93, "The model's own savings and cost figures imply a $55,000 net benefit");
            case "RENEWAL_PRICE_MISMATCH" ->
                    names.contains("FinanceModel.md") ? new Verdict(Disposition.CONFIRMED, .86, "The vendor renewal price exceeds the finance model assumption by $22,000 in each renewal year") : new Verdict(Disposition.UNCERTAIN, .4, "Finance model evidence missing");
            case "BUDGET_CEILING_EXCEEDED" ->
                    names.contains("VendorProposal.md") ? new Verdict(Disposition.CONFIRMED, .98, "The proposal's itemized first-year cost is $185,000 against a $180,000 ceiling") : new Verdict(Disposition.UNCERTAIN, .4, "Vendor pricing evidence missing");
            case "OUTCOME_TARGET_GAP" ->
                    names.contains("BusinessCase.md") ? new Verdict(Disposition.CONFIRMED, .96, "The proposal sets 22% for year one, below the business case's 30% success measure") : new Verdict(Disposition.UNCERTAIN, .4, "Business-case success measure missing");
            case "MISSING_OWNER" ->
                    new Verdict(Disposition.REJECTED, .99, "The business case names the VP of Customer Operations as executive sponsor");
            case "WORDING_PREFERENCE" -> new Verdict(Disposition.REJECTED, .99, "This is a wording preference without demonstrated decision impact");
            default -> new Verdict(Disposition.UNCERTAIN, .4, "Unknown pattern in scripted verifier");
        };
    }
}
