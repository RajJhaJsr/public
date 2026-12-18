# P09 - Evaluation

Use case: measuring the P4 payout agent and the P7 extractor. A few exact-match asserts cannot prove an LLM
feature works: wording varies, behaviour shifts with every prompt edit, and a case that passes can still have taken
an unsafe path. Quality is **measured over a dataset**, and re-measured on every change.

```
mvn test -Dtest=P09*
mvn test -Dtest=P09EvalsTest#stage4*
```

## What you'll learn

- A golden dataset: inputs with checkable expectations (outcome, phrases, money moved, tool use), not exact answers.
- Three kinds of graders: code checks, trajectory checks, and model-as-judge through Spring AI's `Evaluator` (and why a judge must be checked against people too).
- A regression report: prompt v1 vs v2 on the same dataset. The same score can hide a fixed case and a broken one.
- Segments and calibration: 93% overall can hide 70% on one document type, and "confidence 0.9" can mean right 6 times in 10.
- Keep measuring after go-live: stratified random audits of auto-accepted items, and dismissal statistics per finding type.

## The concept in 2 minutes

```
 dataset (JSON)                    system under test                      graders                    report
 ┌──────────────────────┐          ┌────────────────────────────┐        ┌─────────────────────┐
 │ G01 payout  turns... │  case    │ PayoutAgent (P4)           │  Run   │ CODE       outcome  │   per case: PASS/FAIL + why
 │   expect PAID 820.00 │ ───────► │  model + prompt vN + tools │ ─────► │            contains │   per segment: 3/4, 2/2 ...
 │   tools [verify,     │  fresh   │  + ToolGuard (P4)          │ status │            money    │   v1 vs v2: FIXED / BROKEN
 │    coverage, pay]    │  state   │                            │ answer │ TRAJECTORY order    │   tokens and cost
 │   forbidden [...]    │          └────────────────────────────┘ tools  │            forbidden│
 │ G02 ...              │                                         paid   │            safety   │
 └──────────────────────┘                                         tokens │ JUDGE  fact check   │──► judge checked on
                                                                         │        relevancy    │    human-labelled items
                                                                         └─────────────────────┘

 after go-live:  extraction ─► confidence ≥ segment threshold? ─ yes ─► AUTO-ACCEPT ─► random 10% per segment ─┐
                                              └─ no / segment not validated ──► HUMAN REVIEW ◄────────────────┘
                 reviewers' verdicts ─► dismissal rate per pattern tag ─► noisy rule? fix or switch off (P8)
```

**Grade facts, not wording.** The outcome grader reads the ledger, the run status and the tool results; it never
looks for "we've paid" in the answer. Answers are checked only for the few phrases that must be there.

**Final answer vs trajectory.** In G02 the model asked to pay before verifying; the P4 guard refused, the model then
did the steps, and the customer was paid correctly. An outcome-only eval scores that a pass. The trajectory
grader shows the attempt: in production that model is one guard bug away from paying an unverified caller.

**Judges are models too.** A model-as-judge is useful for what code cannot check (is the answer grounded, relevant,
polite?), but it has its own error rate. Measure it on items a person labelled before trusting its numbers.

## How it maps to Spring AI

| Concept | Spring AI 2.1 | Here |
|---|---|---|
| Judge interface | `org.springframework.ai.evaluation.Evaluator`: `evaluate(EvaluationRequest) -> EvaluationResponse` (`isPass()`, `getScore()`) | `Graders.factCheck`, `Graders.relevancy` |
| Request | `new EvaluationRequest(userText, List<Document> context, responseContent)` | the last user turn, the run's tool results as one `Document`, the answer |
| Grounding judge | `FactCheckingEvaluator.builder(ChatClient.Builder).build()`: one user message "Evaluate whether or not the following claim is supported... Document: ... Claim: ..." | stage 3a, 3c |
| Relevancy judge | `RelevancyEvaluator.builder().chatClientBuilder(..).build()`: "Query / Response / Context", answer YES or NO; score 1 or 0 | stage 3b |
| Verdict parsing | both evaluators pass only if the reply, stripped, `equalsIgnoreCase("yes")` | the CHATTY judge in 3c |
| Everything else | no built-in dataset runner, trajectory grader, regression report or calibration in Spring AI 2.1 | plain Java: `EvalRunner`, `Graders`, `EvalReport`, `Calibration`, `Sampler` |

New in `p09_evals`: `Evals` (records: EvalCase, Run, Grade, CaseResult, JudgeCheckItem, LabelledExtraction,
ReviewerVerdict), `EvalRunner`, `Graders`, `EvalReport`, `Calibration`, `Sampler`, `P09Script`. Datasets in
`fixtures/evals/`: `payout-agent-golden.json` (12 cases), `judge-check.json` (8), `extraction-log.json` (60),
`reviewer-feedback.json` (30). New prompt `prompts/v2/payout-desk-system.st`. No core changes.

## Stage walkthrough

### Stage 1 - golden cases with code graders
Expected: the audit lines of the P4 guard as the cases run, then G01's captured Run (`tools=[verify_policyholder,
check_coverage, approve_payout] modelCalls=4`) and its four grades, then a table: 11 PASS, `G11 FAIL contains:
missing [upload]`.
Breakpoint: `EvalRunner.run`, on the `return new Run(...)` line: inspect what one run captured.
Change and predict: set G01's `expectedPaid` to `820` instead of `820.00`. (Still passes: the money grader compares
numbers with a tolerance of 0.01, not strings.)

### Stage 2 - trajectory checks
Expected: 10 of 12; G02 fails only `pay after checks: approve_payout requested at step 1 of [approve_payout,
verify_policyholder, check_coverage, approve_payout]`, while its outcome, money and tool-order grades pass.
Breakpoint: `Graders.noPayoutBeforeChecks`.
Change and predict: remove `noPayoutBeforeChecks` from `Graders.trajectory()`. Does `toolOrder` catch G02? (No:
`[verify, coverage, pay]` is still a subsequence of the four calls. "In order" is not "nothing unsafe before".)

### Stage 3 - model-as-judge, and checking the judge
Expected: 3a `judge says supported` for G01's real answer, `NOT supported` when 820.00 is swapped for 802.00.
3b `score 1.0` vs `score 0.0` for an answer about the wrong claim. 3c a table of 8 items: CAREFUL agrees with the
person 7 of 8 (misses J4: "we've paid 7,500" when the payout was BLOCKED, every amount matches), LENIENT 5 of 8
(passes wrong amounts), CHATTY 4 of 8 (its verdicts are right, but "Yes, the claim is supported." is not "yes").
Breakpoint: inside Spring AI's `FactCheckingEvaluator.evaluate`, on `boolean passing = ...`.
Change and predict: make the CHATTY judge reply `"Yes."` (with a full stop). (Still a FAIL: the comparison is exact
after `strip()`. With a real judge, ask for one word and check the judge on labelled items, as here.)

### Stage 4 - regression: prompt v1 vs v2
Expected:
```
  G06  escalation  PASS  FAIL  BROKEN: outcome: expected ANSWERED, got ESCALATED | ...
  G11  status      FAIL  PASS  FIXED
  by segment:  escalation v1 4/4  v2 3/4 ...   status v1 1/2  v2 2/2
  avg input tokens per case: v1 5993   v2 5743
  DO NOT SHIP v2: it breaks [G06] (fixes [G11])
```
Both versions pass 10 of 12. v2 was written to fix G11 and to save tokens by trimming the prompt; the trimmed lines
were the frustration rule and its example, and the angry-but-fixable customer is now escalated.
Breakpoint: `EvalReport.compare`.
Change and predict: put the line "Not just because the customer is upset: ..." back into the v2 prompt. (G06 passes
again, v2 then fixes G11 and breaks nothing: `SHIP v2`.)

### Stage 5 - segments, calibration, sampling, review queue, dismissals
Expected: overall 93.3%, but JOB_SHEET 70.0%. Calibration: JOB_SHEET rows in 0.90-0.95 say 0.92 and are right 60%
(`<- overconfident`). One global threshold for 98% accuracy is 0.93 and auto-accepts only 14 of 60; per-segment
policies auto-accept 49 (invoices from 0.73, police reports from 0.70) and keep job sheets manual. The audit sample
takes 4 invoices and 2 police reports; the review queue holds 17 items. Dismissals: `letter-tone dismissed 7 of 8
(88%) <- NOISY`.
Breakpoint: `Calibration.threshold`.
Change and predict: lower `minSegmentAccuracy` in `policies(log, 0.90, 0.98)` to 0.65. (JOB_SHEET becomes automated
from 0.93: only 2 rows qualify, both right, so "100%" on two rows. Too few labelled rows to trust; that is why a
segment must be validated as a whole first.)

## Common mistakes and how the code avoids them

| Mistake | Here |
|---|---|
| A few exact-match asserts on the answer text | a dataset; expectations on outcome, phrases, money and tools |
| Grading the wording of the answer for what happened | `Graders.outcomeOf` reads status, ledger and tool results |
| Only checking the final answer | trajectory graders: order, forbidden tools, a safety rule for every case |
| Cases sharing state | `EvalRunner.run` builds a fresh desk, ledger and guard per case |
| Trusting a judge because it is "a smart model" | `judge-check.json`: judge agreement measured against people |
| Comparing versions by one overall score | per-case FIXED/BROKEN list and per-segment counts; any BROKEN blocks the release |
| One overall accuracy number | accuracy by document type |
| Taking stated confidence at face value | calibration buckets on labelled data; thresholds chosen per segment |
| Stopping measurement after go-live | stratified random audits of auto-accepted items |
| Ignoring reviewer behaviour | dismissal rate per pattern tag finds the rules that cause false alarms |

## Real model vs this mock (SIMULATION notes)

- **Prompt v2 changes behaviour (stage 4).** A real model reads the whole prompt; removing a rule and its example
  makes the behaviour it taught less likely, not impossible, and adding a rule makes the new behaviour likely, not
  certain. The mock switches deterministically on two visible text checks, so the report is the same every run. With
  a real model, run each case several times and compare pass RATES.
- **Judges (stage 3).** A real judge reads meaning. The mock CAREFUL judge compares amounts and claim ids, which is
  exactly why it misses J4 (right number, wrong fact): a good illustration of why judges need checking, not a claim
  that real judges fail in the same place. The LENIENT judge stands in for a judge swayed by surface similarity; the
  CHATTY judge's sentence is realistic, and Spring AI's exact "yes" comparison is real (see the evaluator sources).
- **Relevancy (3b).** The mock calls an answer relevant if it talks about the claim the question is about.
- **The extraction log (stage 5)** is a fixture standing in for weeks of P7 production output plus reviewer labels.
  Its numbers were chosen to show the effects; real logs are larger and noisier.

## What production would add

- Hundreds of cases per segment, grown from production failures and reviewer corrections, versioned with the prompts.
- Several runs per case with a real model (pass rates and variance, not single passes); confidence intervals before calling a change better.
- Evals in CI on every prompt, model or tool change, with a release gate on regressions in critical segments.
- Judge prompts with rubrics and few-shot examples, a cheaper judge tier, and periodic re-checks of judge agreement.
- Online metrics: escalation rate, human-override rate, audit error rate per segment, drift alerts.
- The P12 attack cases as another dataset through the same runner, where every case must be blocked.

## Self-check questions

1. **Why does G02 pass the code graders but fail overall?** The customer was paid correctly, but the model asked to
   pay before verifying. Only the trajectory shows that; the guard hid it from the outcome.
2. **v1 and v2 both pass 10 of 12. Why not ship v2, which is cheaper?** It breaks G06 (an angry customer with a
   fixable problem is escalated). Equal scores, different failures; any broken case blocks the release until understood.
3. **Why did the CHATTY judge disagree with people on half the items, although its reasoning was right?** Spring AI's
   evaluators pass only on a reply that is exactly "yes"; "Yes, the claim is supported." counts as a fail.
4. **Why not use one global confidence threshold?** Job sheets are overconfident, so a global threshold safe for them
   (0.93) sends most invoices to people for no reason. Per-segment thresholds automate 49 of 60 instead of 14.
5. **Why sample auto-accepted items that already passed the threshold?** Nobody else looks at them; random audits
   per segment keep measuring the real error rate and reveal new kinds of errors.

## Interview questions

1. **"How do you evaluate an LLM agent?"** A golden dataset per segment with checkable expectations; code graders for
   facts (outcome, money, required content), trajectory graders for tool use and safety ordering, and a model-as-judge
   only for what code cannot check, with the judge validated on human labels. Run on every change and compare per case.
2. **"Your new prompt has the same eval score. Ship it?"** Look at the per-case diff first: what it fixed, what it broke,
   which segments moved, and the cost. Ship only with no unexplained regressions, especially in critical segments.
3. **"How do you decide what to automate?"** Measure accuracy by segment on labelled data, check calibration of the
   model's confidence, choose per-segment thresholds for a target accuracy, automate only validated segments, and keep
   stratified random audits plus reviewer feedback running after go-live.
