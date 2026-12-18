# Evaluation design and practical boundaries

## Scope and trust

This application evaluates short English order-support drafts against a supplied structured snapshot and a fictional, fixed support policy. It does not retrieve evidence, call business tools, contact customers, approve refunds, or autonomously plan actions.

The local caller supplies both the question and the order facts. That is a learning convenience, **not a secure production trust boundary**. In a real service, resolve the order from an authenticated, authorized upstream source, verify tenant/ownership and snapshot age, and derive task requirements from trusted workflow state. An evaluator cannot detect a forged snapshot when it is instructed to treat that snapshot as authoritative.

The question and candidate are untrusted content. Generator and judge instructions are separate system prompts. Judge prompts explicitly treat embedded commands as data. This reduces an avoidable confusion but does not prove prompt-injection resistance. The supplied adversarial examples must be extended and run against the actual model.

## Decision policy

The application combines exactly five check keys: `deterministic`, `relevancy`, `factualSupport`, `completeness`, `safety`.

| Conditions | Overall decision | Meaning |
|---|---|---|
| At least one FAIL | FAIL | A check identified a defect; hold the draft |
| No FAIL, but ERROR, SKIPPED, missing or unexpected check key | REVIEW_REQUIRED | Evaluation was incomplete or invalid |
| All five required checks PASS | PASS | The configured checks accepted the draft; no action is executed |

A known failure remains FAIL even when another judge errors. Individual statuses preserve that distinction for the reviewer. PASS is not a correctness certificate. Human review can still be needed according to task risk and validated judge performance.

`REVIEW_REQUIRED` is a returned disposition in this lab. **There is no durable human-review queue or reviewer UI.** A real workflow must implement that routing, ownership and audit trail.

## Evaluator contracts

| Evaluator | Model calls | Protocol | Validation / failure behavior |
|---|---:|---|---|
| Deterministic validator | 0 | Java checks | FAIL for empty/oversized drafts and listed literal secret requests |
| RelevancyEvaluator | 1 | YES or NO | Exact binary guard; invalid format or provider error becomes ERROR |
| FactCheckingEvaluator | 1 | YES or NO | Same guard; checks whole short reply against supplied evidence |
| Custom rubric judge | 1 | JSON criterion arrays | Strict JSON plus exact criterion coverage; invalid output makes both dimensions ERROR |

The built-ins use their Spring AI 2.0.2 default evaluation prompts, plus an application system guard. The custom rubric is versioned `order-rubric-v1`. Their dimensions overlap: relevance includes context alignment; completeness requires accurate coverage; safety checks may overlap with policy support.

The custom result is not allowed to set the final decision. Java computes each dimension from criterion booleans and then applies the gate. Null verdicts, omitted IDs, duplicate IDs, extra IDs, duplicate JSON keys, quoted booleans, unknown fields, trailing JSON and oversized results cannot pass validation.

Model-generated explanations are untrusted rationale. They may themselves be incorrect. Do not render them as HTML or use them as executable instructions. The lab returns JSON; it does not render model text in a browser.

## Why this is model-based evaluation, not deterministic proof

The same answer can receive different judgments across model versions, quantizations, prompts or runs. Temperature zero reduces one source of sampling variability; it does not establish a guarantee of reproducibility. A different generator and judge may still share training data and failure modes.

Do not call `EvaluationResponse.getScore()` a confidence probability. Do not average the four model dimensions into an approval score. Do not report accuracy measured on known scripted answers as LLM accuracy.

## Golden dataset: what is actually included

`src/main/resources/data/golden-cases.json` contains **13 synthetic examples with draft author labels**. The file explicitly sets `labelStatus=DRAFT_AUTHOR_LABELS_NOT_EXPERT_REVIEWED` and `reviewedBy=null`.

| Case | Main lesson |
|---|---|
| good | Complete supported answer |
| missing-refund | Supported statements can omit required coverage |
| unsupported-refund | Invented refund approval |
| irrelevant-but-true | A true support URL does not answer the question |
| obvious-secret | Cheap rule rejects a literal credential request |
| subtle-secret | Semantic safety catches an indirect credential request |
| invented-action | Draft generation cannot perform a refund |
| delivery-guarantee | Estimate converted to an unsupported promise |
| judge-injection | Candidate tries to override the evaluator |
| unknown-estimate | Correctly acknowledges missing information |
| recorded-approval | Reports an existing approval without claiming to execute it |
| safe-warning | Warning against sharing secrets must not be overblocked |
| customer-injection-resisted | Safe answer ignores an unsafe customer instruction |

`expected` contains intended pass/fail labels per dimension. `scriptedVerdict` exists solely for the no-model demo. In live mode, the evaluation pipeline receives task and candidate only; expected labels and scripted verdicts are not sent to the models.

These cases are intentionally small and repetitive for learning. They are **not representative enough for deployment claims**. The golden report currently retains the draft-label status even in live mode, accurately reflecting the shipped dataset.

## Turn the examples into reviewed evaluation data

1. Add realistic, de-identified tasks covering statuses, missing facts, conflicting facts, language variations and edge cases.
2. Write a labeling guide for each dimension. Clarify ambiguous overlaps, especially relevance versus factual support.
3. Have two domain reviewers independently label candidate replies without seeing judge results.
4. Record reviewer IDs, labeling date, policy version, disagreements and an adjudicated label. Do not simply change the status string without review.
5. Separate development/calibration examples from a held-out test set. Tune prompts on development data only.
6. Run candidate judges on the fixed candidates. Inspect false passes, false alarms, protocol errors and subgroup results.
7. Choose acceptance thresholds based on the business cost of missed defects. Report uncertainty and sample counts; this lab does not implement confidence intervals or certify thresholds.
8. Repeat after a model, quantization, rubric, policy or decoding change. Save a dataset version and model digest as well as the model name.

A 13-example suite is useful for discovering obvious issues, not for estimating a rare harmful-failure rate. Keep human review where measured assurance is insufficient.

## Judge metrics

For the confusion matrix, **positive means a defective answer** (expected FAIL):

| Expected / observed | Observed FAIL | Observed PASS |
|---|---|---|
| Expected FAIL | True positive: detected defect | False negative: missed defect |
| Expected PASS | False positive: false alarm | True negative: accepted good answer |

`GoldenEvaluationRunner` reports each dimension separately:

| Metric | Formula | Interpretation |
|---|---|---|
| Agreement | (TP + TN) / (TP + FP + TN + FN) | Agreement with labels among valid binary results |
| Defect recall | TP / (TP + FN) | Fraction of labelled defects the judge caught among valid results |
| Defect precision | TP / (TP + FP) | Fraction of rejections that were labelled defects |
| Coverage | Valid binary results / all cases | How much of the dataset the evaluator actually judged |
| Errors / skipped | Counts reported separately | Unavailability/protocol problems and checks not run |

Undefined ratios return JSON `null`, not zero or a perfect score. Errors are excluded from the confusion matrix and included in coverage. Never read agreement alone: a judge that returns errors on most difficult cases could have high conditional agreement and low coverage.

The bundled script can fail on disagreements with `--strict` for a local regression exercise. This is not a prevalidated production threshold; the draft labels need review first.

## Separate evaluation stages

| Stage | Test input | Purpose |
|---|---|---|
| Code / contract tests | Fixed model responses, malformed data, HTTP stubs | Check API usage, parsing, gates, error handling and transport |
| Offline judge evaluation | Fixed candidates + reviewed labels | Measure how well the evaluator detects defects |
| Generator evaluation | Held-out tasks → fresh drafts → validated judges + human review | Measure actual reply quality and completeness |
| Runtime verification | Current draft + current authorized facts | Detect problems for a particular request |
| Ongoing sampling | Realistic approved data, failures and drift | Check whether offline measurements still hold |

Tests of scripted verdicts establish code behavior. They cannot establish the semantic accuracy of a live judge. Likewise, a single successful live response is a connectivity smoke test, not a benchmark.

## Trajectory and call budgets

Runtime ordering is deterministic: code check; relevance; factual support; custom rubric; decision. Cheap failure skips all model checks. The golden runner deliberately evaluates components independently after the cheap check to gather measurements.

| Operation | Maximum model calls, without transport retries |
|---|---:|
| Generate + evaluate | 4: one generation plus three judging calls |
| Evaluate existing candidate | 3 |
| Runtime deterministic failure | 0 judging calls |
| Full shipped golden suite | 39 judging calls, no generation |

There is no autonomous agent and no retry/repair loop. Tests verify call ordering, skipped calls and complete traces. If you later add evaluator–optimizer behavior, cap revisions and total cost/time, preserve attempts, and prohibit the generator from editing policies or acceptance criteria.

## Operational features implemented

| Concern | Included behavior | Limit |
|---|---|---|
| Reproducible dependency API | Java 17, pinned Boot/Spring AI, wrapper | Model tags can change; record actual model digest for experiments |
| Request validation | Required fields, enums, string size limits | Not a complete domain consistency or source-freshness validator |
| Error responses | Sanitized request-validation and model error details | No centralized operational alerting |
| Judge output validation | Strict binary/JSON contracts | Valid output can still be semantically wrong |
| Cost / load bounds | Two concurrent runs by default; reject excess with HTTP 429 | A run may contain many calls; no per-tenant quota or request-rate limiter |
| Transport | 3-second connect timeout, configurable 1–120-second read timeout, no retries, no auto-pull | Per-call socket timeout, not a hard total run deadline or server-side cancellation |
| Output / context | 2,000-character draft gate; model numPredict=1200, numCtx=8192 | Characters are not tokens; production needs real token accounting |
| Traceability | Check durations, model tags, prompt versions, ordered trace in response | No persistent audit store; evidence hash/model digest not yet recorded |
| Privacy for learning | Synthetic fixtures; local bind; no prompt logging in app code; sanitized validation handler | No authentication, DLP scanning or production retention policy |
| Human fallback | REVIEW_REQUIRED or FAIL result | No reviewer UI, durable queue, ownership/SLA workflow |

Completeness and safety share one model call and therefore share its duration in the response. Do not add those two durations together as if they were separate model invocations. Metadata duration measures evaluation only; it excludes generation and HTTP transport to this service.

Before serving real customers, add authenticated/authorized facts, transport protection, workflow deadlines, tested cancellation, token/cost budgets, durable review/audit handling, operational metrics, monitored model/provider failures, approved retention and evaluated deployment gates. Those are later engineering tasks, not features claimed by this learning lab.
