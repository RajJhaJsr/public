# Project 6 — Business Decision Workflow Tutorial

## Goal and scenario

This lab evaluates a fictional procurement decision: whether to buy ClearDesk's customer-support automation service. The evaluator compares a business case, a vendor proposal, and a finance model. It identifies price arithmetic, benefit assumptions, renewal terms, and business-fit concerns, then routes uncertain findings for human review.

The goal is to learn controlled workflow patterns, not to automate purchasing. The sample documents and model responses are synthetic. The scripted evaluator isolates orchestration behavior; it does not measure prompt quality or provide real procurement advice. Java 21 and Maven are required. Project 1's tool-loop concepts and Project 5's structured-output concepts are useful background, but neither is required to run this lab.

## Runtime architecture

| Phase | Inputs | Execution mechanism | Output |
|---|---|---|---|
| Scope | Decision request and document catalog | Model route constrained by host policy | Enabled business criteria |
| Planning | Document dependency map | Fixed or adaptive application planner | Review task list |
| Document pass | One numbered business document | Bounded executor and fresh ChatClient | Typed findings |
| Reconciliation | Related proposal, case, and finance evidence | Dedicated ChatClient request | Cross-document findings |
| Consolidation | Findings and task errors | Evidence validation and stable-key deduplication | Unique candidates and coverage gaps |
| Verification | Candidate claim and original evidence | Fresh request without prior reasoning or confidence | Typed verdict |
| Routing | Verdict and threshold | Deterministic host logic | Decision brief, human review, or dismissal |

The main path orchestrates independent model requests in Java. It does not create cooperating autonomous agents. Stage 6.1 includes a small tool-using agent as a comparison.

## Structured contract

`Domain.Finding` carries an ID, business category, severity, primary document and line, related evidence, issue, business impact, recommended next step, detected pattern, and model-reported confidence. `Domain.Verdict` carries a disposition, confidence, and reason. `Domain.Report` includes review routes, failed tasks, and completed tasks. `Report.complete()` means there are no execution or evidence failures; it does not mean a purchase is safe or that human review is unnecessary.

`SpringReviewModel.typed` uses Spring AI ChatClient's `.entity(type, s -> s.validateSchema())`. The stub ChatModel returns fixture JSON. Schema validation checks the output shape; `Criteria.valid` checks that cited document lines and required fields exist. A valid citation alone does not prove that the business claim is correct, so the workflow requests a separate semantic check.

## 6.1 — Augmented model, workflow, and agent

An augmented model receives context for a single request. A workflow has host-controlled steps. An agent chooses its next tool call from model output.

`Workflows.augmented` supplies the business case to one summary request. `Workflows.chain` makes two predetermined calls. `AgentComparison.run` registers the scoped `read_business_document` tool, then uses `ManualAgent` and Spring AI's `ToolCallingManager`. The scripted agent reads the business case, then the proposal, and reports that itemized first-year fees exceed both the quoted amount and the business-case ceiling.

Runtime comparison: one augmented request, two fixed workflow calls, or three agent model calls and two document reads. The tool only accepts exact fixture document names; it cannot read arbitrary files. Model calls and tool calls have count and elapsed-time budgets.

Prefer a fixed workflow when the questions and order are known. Use an agent when the next evidence source genuinely depends on what the prior source says. A production integration also needs transport-level deadlines and access controls.

## 6.2 — Prompt chaining

`Workflows.chain` first asks for decision priorities, then passes that summary into a second request that turns it into checks. Every operation creates a fresh ChatClient; prior conversation state is not implicit.

The scripted model makes two calls, which CoreChecks counts. Run with `--trace` to inspect the prompts. A real integration should pass typed intermediate results where possible and add retry and end-to-end deadline policies.

## 6.3 — Fixed sequential workflow

The fixed plan evaluates the business case, vendor proposal, and finance model, then reconciles the documents. `Workflows.sequential` runs tasks in order, applies a bounded wait to each, and retains both successful results and failures.

The standard criteria produce six candidates across these passes. A failed document review is reported as a coverage gap; it is not silently treated as a clean result. Fixed plans are useful when review order is known. If later work depends on successful earlier work, add an explicit prerequisite gate.

## 6.4 — Routing workflow

Financial questions should focus on costs, benefits, and budget exposure. Strategic questions focus on objectives, delivery, and material assumptions. A full business-case request enables all host-approved criteria.

`SpringReviewModel.route` maps structured output to `Routing(Route route)`. `Workflows.routed` intersects that model choice with categories enabled by the host. The model cannot turn on criteria that the application disabled. This example changes the enabled categories while retaining the same task topology.

Use deterministic routing when the request already identifies the question. Production systems should log excluded categories and test each supported route. An invalid route should fail clearly rather than expand to a full review.

## 6.5 — Parallel review

The three document-level checks are independent and can run in parallel. Cross-document reconciliation remains a separate pass because it needs evidence from more than one document.

`Workflows.parallel` uses a fixed thread pool and a shared wait budget. A fresh `ReviewModel` handles each task. Results are collected in submission order for stable output. Timeouts and model errors are preserved as failures; completed results survive a partial failure.

Real deployments need provider rate limits, bounded batch sizes, token budgets, cancellation-aware clients, distributed traces, and an overall workflow deadline.

## 6.6 — Adaptive task decomposition

The adaptive plan starts with `BusinessCase.md`. Its dependency points to `VendorProposal.md`, which points to `FinanceModel.md`. After inspecting the related documents, the planner schedules reconciliation. A task budget of four completes this fixture; a budget of one records a coverage gap.

The dependency graph and planner are fixture-supplied Java logic, not model-generated plans. A production system could build a document relationship map from procurement metadata, let a model suggest typed follow-up checks, then validate document access and task budgets before execution. Avoid unbounded exploration.

## 6.7 — Explicit business criteria and severity

`Criteria.prompt` defines FINANCIAL, STRATEGIC_FIT, DELIVERY, ASSUMPTION, and PRESENTATION categories, while `Criteria.allowed` enforces host policy independently of the prompt. Findings need an exact citation, a decision impact, and a practical next step. Severity should reflect business exposure:

| Severity | Business example | Suggested handling |
|---|---|---|
| CRITICAL | Terms could make the purchase legally or financially nonviable | Escalate immediately to accountable leaders and counsel |
| HIGH | Likely budget overrun or failure of a required outcome | Resolve before approval |
| MEDIUM | Material but bounded uncertainty in costs or delivery | Validate assumptions and update the decision case |
| LOW | Limited impact on the decision | Include only when useful to the decision maker |

The positive examples include a $170,000 quoted total whose itemized fees sum to $185,000 and a vendor year-one outcome target of 22% against the business case's 30% requirement. The negative sample finding claims there is no executive sponsor even though the case names the VP of Customer Operations. The presentation-only preference is not decision material and is excluded by standard criteria.

Prompts are not a security boundary. Treat document contents as untrusted evidence and enforce allowed categories and document access in application code.

## 6.8 — False-positive reduction

`Quality.metrics` compares the candidates with fixture truth: F-QUOTE, F-NET, F-RENEWAL, F-OUTCOME, and F-BUDGET. With every category enabled, the evaluator produces five true and two false candidates (about 71% precision). Standard criteria omit presentation noise and produce five true and one false candidate (about 83%). Temporarily disabling ASSUMPTION removes the false missing-owner candidate (100% precision on this tiny fixture).

These figures measure only scripted fixture output. They do not show that a real model became more accurate. Disabling a category can hide valid business risks. Production evaluation needs labeled, held-out cases by category and impact, along with dismissal review before criteria are changed.

## 6.9 — Per-document review

`ReviewModel.local` receives one numbered document. The business-case pass contains a deliberately false missing-sponsor claim. The vendor-proposal pass detects the quote arithmetic mismatch. The finance-model pass detects that gross savings were presented as net benefit. The broader criteria also surface a presentation-only candidate, which standard criteria exclude.

The local pass does not see the other documents, so it cannot establish that the renewal schedule conflicts with the finance model. Keep evidence line mappings stable when documents are versioned, and include only the material surrounding context required for a decision.

## 6.10 — Cross-document reconciliation

The vendor proposal's itemized fees total $185,000 against the business case's $180,000 ceiling (F-BUDGET). It sets renewal subscription at $132,000 per year in years two and three, while the finance model assumes $110,000 in all three years. `ReviewModel.integration` cites each side and calculates a $44,000 three-year subscription shortfall (F-RENEWAL). It also compares the proposal's 22% first-year automation target with the business case's required 30% target and raises F-OUTCOME, a strategic-fit gap.

In production, partition reconciliation by connected proposal, contract, budget, and operating-plan facts. Limit document size and retain provenance for every cited assumption.

## 6.11 — Independent review with fresh context

A model can preserve its earlier assumptions when asked to review its own answer in the same conversation. `Workflows.verify` creates a fresh model instance per distinct candidate. `SpringReviewModel.verify` passes the candidate claim, location, related evidence, and original documents, while excluding the earlier confidence and generation history.

The scripted verifier rejects F-OWNER despite its generator's .96 confidence, because the business case explicitly names a sponsor. A fresh request alone does not guarantee independent judgment. Real evaluations should use labeled examples and separately designed review prompts, and may compare different model families.

## 6.12 — Multi-pass decision review

`Workflows.fixed` runs focused document checks and reconciliation. `verify` validates evidence, applies enabled criteria, deduplicates candidates by document, line, and detected pattern, and requests an independent check. The standard plan has six candidates: four are reportable, one is dismissed, and one needs human review.

Failed tasks remain visible and prevent a complete report. Deduplication keys may merge distinct issues in production; preserve provenance and evaluate semantic identity before using findings to drive an approval gate.

## 6.13 — Consolidation and confidence-based routing

The demo threshold is .90. A confirmed candidate at or above the threshold is eligible for the decision brief. A rejected candidate at or above the threshold is dismissed. An uncertain or lower-confidence result goes to human review. A model exception becomes an uncertain result plus a coverage failure. Host-disabled categories are dismissed without an extra model call.

| ID | Generator confidence | Verifier confidence | Route |
|---|---:|---:|---|
| F-QUOTE | .98 | .98 | REPORT |
| F-NET | .94 | .93 | REPORT |
| F-RENEWAL | .86 | .86 | HUMAN_REVIEW |
| F-BUDGET | .98 | .98 | REPORT |
| F-OUTCOME | .96 | .96 | REPORT |
| F-OWNER | .96 | .99 (rejected) | DISMISSED |
| F-PRESENTATION | .91 | Host policy | DISMISSED |

Confidence is not calibrated by this fixture. Before any automated use, calibrate by business category and impact against representative labeled cases, track accepted and dismissed findings, and keep an accountable human decision maker. `REPORT` means eligible to surface; it is not approval to buy or release funds.

## Framework reference

- [Spring AI workflow patterns](https://docs.spring.io/spring-ai/reference/api/effective-agents.html)
- [Spring AI ChatClient](https://docs.spring.io/spring-ai/reference/api/chatclient.html)
- [Spring AI structured output](https://docs.spring.io/spring-ai/reference/api/structured-output.html)
- [Spring AI schema validation](https://docs.spring.io/spring-ai/reference/api/structured-output/validation.html)

The examples implement orchestration with standard Java. Spring AI provides model abstractions, prompts, structured output, and tool calling. Scheduling, evidence scope, and business review routing remain application responsibilities.

## Certification mapping

| Task | Stages | Coverage |
|---|---|---|
| 1.6 | 6.1–6.6, 6.9–6.10 | Fixed vs adaptive decomposition, focused document and cross-document analysis |
| 4.1 | 6.7–6.8, 6.13 | Explicit criteria, severity, false-positive monitoring, category controls |
| 4.6 | 6.9–6.13 | Fresh-context independent verification, multi-pass architecture, confidence routing |
| Reuse 4.4/5.5 | 6.8, 6.13 | Typed output, evidence checks, feedback, and review routing; real calibration is outside this lab |

## Exercises

1. Increase parallel capacity and compare task timings with injected delays. Add an overall workflow deadline.
2. Add a supported cost assumption to the finance model and measure whether disabling ASSUMPTION reduces recall.
3. Add a third-party contract document and demonstrate how adaptive review handles its dependencies and task budget.
4. Connect a real provider behind `ReviewModel`. Use a held-out, labeled business-case set to evaluate it; do not treat the scripted fixture as a quality benchmark.
5. Calibrate thresholds by category and impact, then build a durable human decision queue that blocks approval when evidence coverage is incomplete.
