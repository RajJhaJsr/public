# P08 - Workflow patterns and review pipelines

Use case: QA review of closed claim decisions at Kestrel Mutual, and drafting decision letters. Eight closed
decisions (`fixtures/closed-decisions.json`) hide five real problems and one cross-claim problem: a missed
excess, a decline letter with no complaints route, a gradual leak paid in error, a borderline storm claim, and one
invoice paid on two claims.

```
mvn test -Dtest=P08*
mvn test -Dtest=P08WorkflowsTest#stage3*
```

## What you'll learn

- A **workflow** (code fixes the steps) vs an **agent** (the model picks the steps), and why the simplest one that works wins.
- Four workflow patterns built from plain ChatClient calls: prompt chaining, routing, parallelisation (sectioning and voting), and evaluator-optimizer. Plus dynamic decomposition for open questions.
- Review precision comes from **explicit criteria with concrete examples**, not from "be conservative". A noisy category is switched off until it is fixed.
- One finding format (location, issue, severity, fix, pattern tag, confidence), with low-confidence findings routed to people.
- Self-review is weak; an independent reviewer with fresh context catches more. Per-claim passes miss what only a cross-claim pass can see.

## The concept in 2 minutes

```
 WORKFLOW: code decides the steps                          AGENT: the model decides the steps (P2, P10)

 1 Prompt chain       decision ─► [coverage] ─note─► [amount] ─note─► [letter] ─► findings
                                   "excess 250" is the note the amount step needs

 2 Routing            decision ─► [classify: cheap model] ─► HOME_WATER ─► [water prompt, mock-sonnet]
                                                         └─► MOTOR_GLASS ─► [glass prompt, mock-haiku]

 3 Parallel           sectioning:  ┌► [coverage] ┐          voting:   ┌► COVERED     ┐
                      decision ────┼► [amount]   ├► merge   question ─┼► NOT_COVERED ├► majority 3/5
                                   └► [letter]   ┘                    └► ...         ┘  agreement 60% -> person

 4 Evaluator-         facts ─► [writer] ─draft─► [checker + criteria] ─ passed ─► letter
   optimizer                       ▲                     │ problems
                                   └──── exact problems ─┘   (max 3 rounds, then a person)

 5 Dynamic plan       question ─► [planner: map + prioritised plan] ─► run top step ─► learned ─┐
   (open questions)                    ▲                                                    │
                                       └──────────── re-plan with what was learned ─────────┘
```

**Which one?** If you can write the steps down in advance, use a workflow: it is cheaper, testable and the same
every time. Use a chain when steps depend on each other; sectioning when parts are independent; routing when
inputs differ in kind or difficulty; voting when one answer is unreliable and you want a confidence signal;
evaluator-optimizer when quality can be checked against clear criteria. Use a dynamic plan (or an agent) only
when nobody can know the steps up front: "why did water payouts spike?" needs each answer to pick the next question.

**Review precision.** "Flag anything that looks wrong" makes every reviewer invent its own bar. "Be conservative"
sounds stricter but defines nothing: the model drops whatever it is least sure of, real problems included.
What works: named categories, a concrete example per severity level, and lists of acceptable cases vs real
problems. Measure precision per pattern tag; a category that is mostly noise teaches people to ignore *all*
findings, so switch it off (in the prompt and in code) while you improve it.

**Who reviews.** The conversation that made a decision has its reasons in its history and tends to defend them.
A fresh reviewer gets only the case file and the criteria. And a reviewer that sees one claim at a time can never
notice that two claims share an invoice: add one pass over a compact table of all claims.

## How it maps to Spring AI

Spring AI 2.1 has no workflow classes in its library. The patterns are plain Java around `ChatClient` calls
(Spring AI's reference docs describe the same patterns, from Anthropic's "Building effective agents", with example code).

| Concept | Spring AI 2.1 | Here |
|---|---|---|
| One focused step | `ChatClient.create(model).prompt().system(..).user(..).call().entity(Type.class)` | every class |
| Structured step output | `.entity()` -> `BeanOutputConverter` (P7 Option A) | `Findings.StepResult`, `Plan`, `LetterCheck` |
| Model tier per call | `.options(ChatOptions.builder().model("..."))` merged over the model's defaults | `Router` (`mock-haiku` / `mock-sonnet`) |
| Prompt template | `PromptTemplate.builder().resource(..).variables(..).build().render()` | `ReviewCriteria.explicit`, `prompts/v1/qa-criteria-explicit.st` |
| Conversation history | `.messages(List<Message>)` | `QaReviewer.selfReview` |
| Parallel calls | plain Java 21 virtual threads (`Executors.newVirtualThreadPerTaskExecutor()`) | `ParallelRunner` |
| Evaluator | Spring AI's `Evaluator` interface is for scoring answers (P9); here the checker is just another call | `LetterOptimizer.check` |

New classes in `p08_workflows`: `Findings` (records), `ReviewChain`, `DynamicPlanner`, `Router`, `ParallelRunner`,
`ReviewCriteria`, `QaReviewer`, `LetterOptimizer`, `P08Script` (rules) + `P08Data` (the canned findings and drafts).

Core changes (backward compatible): `Domain.ClosedDecision` + `Domain.WeatherEvent` with `Fixtures.closedDecisions()` /
`weatherEvents()`; `MockChatModel` and `AgentTracer` are now safe to call from several threads (`synchronized`,
`volatile`); `new AgentTracer(false)` counts calls and cost without printing. New fixtures: `closed-decisions.json`,
`weather-events.json`; new prompt `prompts/v1/qa-criteria-explicit.st`.

## Stage walkthrough

### Stage 1 - fixed chain vs adaptive plan
Expected: three notes (`coverage: escape of water (section 3), excess 250`, `amount: payout checked against invoice
minus excess 250`, `letter: letter checked`) and one `[MAJOR] CLM-2102 amount ... #deductible-not-applied`. Then five
planner rounds: `[payouts_by_month, weather_events]` -> `[weather_events, repair_shop_share]` -> `[repair_shop_share]`
-> `[duplicate_invoices]` (a step that was not in the first plan) -> `[]` plus the answer: the cold snap explains
*when*, the duplicate AquaDry invoice explains part of *how much*.
Breakpoint: `ReviewChain.review` on `notes.add(...)`; `DynamicPlanner.investigate` on `String step = ...`.
Change and predict: in `closed-decisions.json`, change QA-08's repair shop to "Pipeline Builders". What happens in 1b?
(The shop share becomes `AquaDry Restorations=3`, the "adapt" rule no longer matches, the planner keeps asking
for `repair_shop_share`, and the MAX_ROUNDS safety net throws `No answer after 6 rounds`. The cap is there for
exactly this: a loop that stops making progress.)

### Stage 2 - routing, sectioning, voting
Expected: `CLM-2107 MOTOR_GLASS mock-haiku findings=[] cost=$0.000116` vs about `$0.003` for the two sonnet routes:
the glass claim is reviewed for roughly a twentieth of the price. Sectioning prints three virtual threads, then
`amount: cannot check the payout: no earlier step named the excess []`: run in parallel, the amount step has no
excess, so the finding the chain found is missed. Voting: `NOT_COVERED, counts={COVERED=2, NOT_COVERED=3},
agreement=0.6 -> a person decides`, while the windscreen gets `COVERED=5`.
Breakpoint: `ParallelRunner.sections` after `invokeAll`; `Router.classify`.
Change and predict: vote 1 time instead of 5 on CLM-2105. (Agreement is 1.0 whatever the answer: a single sample
gives no confidence signal. Voting buys you the spread, not only the majority.)

### Stage 3 - vague vs explicit criteria
Expected table:
```
  criteria                   findings  real  precision  recall
  vague                            11     5        45%    100%
  vague + 'be conservative'         7     4        57%     80%
  explicit, tone on                 7     5        71%    100%
  explicit, tone off                5     5       100%    100%
```
then the per-tag counts with `letter-tone reported=2 real=0 <- noisy`, and four findings in the report plus
CLM-2105 (confidence 0.55) in HUMAN REVIEW.
Breakpoint: `ReviewCriteria.explicit`: read the rendered prompt.
Change and predict: lower the routing threshold in 3c from 0.7 to 0.5. (The borderline storm finding goes straight
into the report. Thresholds are a business choice; P9 picks them from labelled data, "calibration".)

### Stage 4 - self-review vs fresh reviewer; per-claim + cross-claim
Expected: `self-review: 0 findings - I stand by my decision ...`, then the fresh reviewer's `[CRITICAL] CLM-2104
coverage ... gradual leak, excluded by 3.4`. The per-claim passes list five tags without `duplicate-invoice`;
the table sent to the cross-claim pass is printed; it returns `[CRITICAL] CLM-2102, CLM-2106 cross-claim Invoice
INV-AD-5521 (AquaDry Restorations) was paid on 2 claims`.
Breakpoint: `QaReviewer.selfReview`, on the second `ChatClient` call: inspect `history`.
Change and predict: in `selfReview`, replace the second call's system prompt with `"ROLE: qa-reviewer\n" + criteria`
and drop `.messages(history)`. (It is now a fresh reviewer, so it reports the CRITICAL finding. Same model,
same criteria: only the context changed.)

### Stage 5 - evaluator-optimizer
Expected: 5a round 1 fails four criteria (amount not explained, `clause 3.1`/`XS`, no payment date, "Dear Customer");
round 2 fixes all of them -> `PASSED after 2 round(s)`. 5b: the payment date is unknown, the writer (rightly) will
not invent one, the checker fails criterion 3 every time -> `ROUND_LIMIT after 3 round(s)`.
Breakpoint: `LetterOptimizer.write`, on `feedback = check.problems()`.
Change and predict: add "stop when the checker returns the same problems twice" to `write`. (5b ends after 2 rounds
instead of 3, one writer call and one checker call cheaper. Same idea as P7's retry: no progress, stop.)

## Common mistakes and how the code avoids them

| Mistake | Here |
|---|---|
| An agent for a job with known steps | `ReviewChain`: three fixed calls, same order, easy to test |
| Running dependent steps in parallel | stage 2b shows the amount step missing its input; `ParallelRunner` is for independent parts |
| Every request on the strongest model | `Router`: cheap classifier + tier per route |
| Classifying what the data already says | `Router.routeInCode`: use the field when it exists; a classifier is for free text |
| "Be conservative" to cut false alarms | explicit categories, a severity example per level, acceptable-vs-problem lists |
| Keeping a noisy category on | per-tag precision; switched off in the prompt AND filtered in code |
| Free-form findings | one `Finding` record with a pattern tag and a confidence |
| Asking the author to check its own work | `QaReviewer.review` runs with fresh context |
| Only per-item review | `crossClaimPass` over a compact table |
| Optimizer loops without a limit, or writers that "fix" by inventing | `MAX_ROUNDS`, then a person; the writer prompt forbids invented dates |

## Real model vs this mock (SIMULATION notes)

- **Vague and "conservative" criteria (3a).** A real model with vague criteria reports whatever seems odd to it, and
  "be conservative" mostly shifts its own confidence cut-off. The mock makes this visible with fixed NOISE and TONE
  lists and a "confidence >= 0.6" filter.
- **Tone stays noisy (3b).** Subjective categories are where real reviewers disagree most. The mock reports two tone
  findings whenever the tone rule is in the prompt.
- **Voting spread (2c).** Real models can give different answers to the same borderline question on different runs.
  (On current Claude models you cannot tune sampling with temperature, so you vote with repeated calls or varied
  prompts.) The mock replays a fixed 3-2 sequence for the borderline claim.
- **Self-review agrees with itself (4a).** Real models tend to stay consistent with reasoning already in their
  context. The mock always defends the decision when "I approved" is in the history.
- **Classifier and letter checker.** A real model reads the description or the letter; the mock checks keywords.
- **Planner (1b).** A real planner's choices come from its reading of the results; the mock's plan changes on
  visible conditions such as "AquaDry Restorations=4" appearing in what was learned.
- **Cross-claim pass (4c).** The mock really scans the table it was sent, so it can only find what is in the prompt,
  which is the point.

## What production would add

- Durable workflow state, so a long review run resumes after a crash (P11).
- Per-step timeouts, retries with backoff and a fallback model; a concurrency limit on parallel calls to respect rate limits (P13).
- Tracing per step and cost per workflow and per route, with a budget guard (P13).
- Criteria versions measured on a labelled golden set before release; precision per pattern tag tracked over time; dismissal statistics from reviewers (P9).
- A review queue UI for low-confidence findings and 3-2 votes, with the reviewer's decision fed back as labels.
- Extraction-tool schemas (P7 Option B) instead of `.entity()` for step outputs, and caching of step results by input hash.

## Self-check questions

1. **Why does the amount step in stage 2b miss the excess problem?** It runs in parallel with coverage, so it never
   receives the coverage step's note naming the excess. Dependent steps belong in a chain.
2. **What does a 3-2 vote tell you that a single answer does not?** That the question is borderline: 60% agreement
   is a confidence signal, used here to route the case to a person.
3. **Why switch off the tone category instead of just ignoring its findings?** Noise in one category makes people
   distrust accurate findings in all categories; removing it from the prompt also stops it distracting the reviewer.
4. **Why does the self-review find nothing on CLM-2104?** Its own decision and reasons are in the history, and a
   model tends to stay consistent with them. A fresh context holds only the evidence and the criteria.
5. **When should the evaluator-optimizer loop stop without passing?** At the round limit, or earlier when the same
   problems come back (no progress), and when a problem cannot be fixed from the facts (an unknown payment date).

## Interview questions

1. **"When would you build a workflow instead of an agent?"** When the steps are known in advance. A workflow is
   cheaper, predictable and testable per step. Use an agent or a dynamic plan only for open-ended tasks where each
   result decides the next step, and still keep safety caps and code-enforced rules.
2. **"Your LLM review tool produces too many false positives. What do you do?"** Measure precision per category on a
   labelled set; replace vague instructions with explicit criteria, one concrete example per severity, and lists of
   acceptable cases vs real problems; switch off noisy categories until fixed; add confidence and route uncertain
   findings to people. "Be conservative" is not a fix.
3. **"How would you review decisions an LLM made?"** With an independent reviewer: fresh context, only the evidence
   and explicit criteria, ideally a different prompt or model. Review each item on its own, then run one pass across
   items for patterns like duplicates. Report findings in one structured format with severity and confidence.
