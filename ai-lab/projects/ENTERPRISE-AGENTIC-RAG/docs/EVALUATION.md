# Evaluation: data, retrieval, answers, judges and trajectories

**Generator ≠ evaluator.** A different role prompt helps separation; a different model/artifact reduces shared failure modes; code validators enforce mechanical facts; experts supply independent labels. None alone establishes correctness.

Runtime order is **deterministic validation → independent structured semantic judgment → human review when required**. Spring's `RelevancyEvaluator` and `FactCheckingEvaluator` are implemented as offline baselines, not as a substitute for runtime claim/requirement coverage and release policy.

## Evaluation layers

| Layer | Fixed input | Evaluated output | Repository support |
|---|---|---|---|
| Extraction | Original PDF/DOCX/Markdown | Canonical blocks, tables, identifiers, locators | Reader tests and real binary fixtures; expert layout/OCR acceptance pending |
| Chunking | Canonical blocks | Children, parents, preserved conditions and source spans | Stable IDs, atomic-clause quarantine, table row/header tests |
| Retrieval | Task + authorized corpus + relevant evidence labels | Ranked child candidates | `scripts/evaluate.py --suite retrieval`; fused and reranked metrics |
| Context assembly | Ranked children | Parent bundle | Source-unit coverage, limits, version and current ACL checks |
| Generation isolation | Fixed oracle context, task and expected facts | Draft | `OfflineEvaluatorMain`; retrieval is bypassed entirely |
| Judge calibration | Fixed candidate + evidence + expert verdict | Accept/reject/unknown and rubric coverage | `SpringBaselines`, `Evaluation.judge`, 600 candidate proposals; expert review/calibration still required |
| End-to-end | Task + corpus + workflow | Released answer/abstention/review state | HTTP suite and generation CLI; does not conflate retrieval with oracle generation |
| Optimizer | Deliberately defective candidate/query | Revised output and extra trajectory | Omission repair and combined query/answer repair tests |
| Trajectory | Actual event stream | Allowed partial order, bindings and budgets | Runtime event grader plus mutation tests |
| Operations | Processes, state and load | Recovery, durability and latency | Real HTTP process restart/restore and bounded fixture load; live infrastructure tests opt-in |

## Dataset status and review process

`eval/manifest.json` describes **100 source documents, 200 task proposals and 600 candidate proposals across 20 source families**. Twelve families are development, four validation and four proposed held-out families. The code generator and this build have seen them, so the last split is not genuinely blinded. Every row is `PENDING_EXPERT_REVIEW`, with no invented reviewer or approval timestamp.

Cases include approval/restriction/prerequisite questions, exact identifiers, tables, comparisons, briefs, missing live state, unanswerable questions and denied access. Candidate variants include proposed grounded answers, unsupported approval and omitted conditions. Some proposed “good” examples may themselves be incorrect; their expert label is null until reviewed.

Before acceptance, domain reviewers must inspect the original documents, task scope, all necessary evidence, expected abstention/disclosures and harmful omissions. Record reviewer identity/date, exact source and expected-answer revisions, adjudicate disagreements, and add unseen independently sourced families. Keep near-duplicate versions and templates in the same split. Freeze a signed evaluation manifest before model/prompt tuning.

`--expert-only` refuses proposed/unapproved tasks. It does not turn a run into production approval. Feedback enters `PENDING_REVIEW`; it is not automatically training data or a new golden label.

## Retrieval metrics and denominators

The CLI obtains the **complete authorized child corpus for the selected task scope** through an admin-only evaluation API, capped at 10,000 chunks. It derives relevance from the proposed source-quote labels and computes metrics on ranked child IDs, not expanded parent text. These are proposed exact-text matching labels until experts approve them. Matching cannot establish semantic equivalence across paraphrases or alternative evidence.

| Metric | Definition |
|---|---|
| Child Recall@K | Unique relevant child IDs retrieved in top K / all relevant child IDs in the eligible corpus |
| Precision@K | Relevant items in first K / K, even if fewer than K are returned |
| Precision returned | Relevant returned items / actual number returned |
| MRR@K | Reciprocal rank of first relevant item within K; 0 if absent |
| nDCG@K | Binary relevant-child discounted gain / ideal gain from the full eligible relevant-child set |
| Evidence-unit recall | Distinct required source quotes found in top K / all required source quotes |
| Label coverage in corpus | Required quotes present anywhere in eligible chunks / required quotes |
| Context-unit coverage | Required quotes retained in final expanded evidence / required quotes |
| Access isolation | Unauthorized results, titles and content must remain absent |

Report K=5,10,20,50 for fused and reranked lists. The reranked pool is capped at 40; K=50 does not pretend 50 items were ranked. A zero-relevance/unanswerable case has recall/nDCG `null`, not a fabricated perfect score. Evidence-unit coverage reveals extraction/label misses even if chunk Recall@K looks perfect after a missing quote failed to map to any indexed chunk.

The Java span-metric helper additionally exposes `discountedUnitCoverage`, a novelty-weighted diagnostic with duplicate credit removed. It is deliberately **not named nDCG** because its labels are spans rather than a complete relevant-chunk universe.

Include ACL/tenant/filter slices, rare exact IDs, tables, version combinations, long documents and unanswerable cases. Compare dense-only, BM25-only, RRF, reranked and parent-expanded variants through controlled experiments; the current CLI reports combined/final ranking, not an automatic full ablation search.

## Generation and Spring AI evaluators

`OfflineEvaluatorMain` evaluates up to 20 fixed oracle-context cases independently of retrieval. For each case it produces a candidate, deterministic schema/citation/coverage validation, expected-fact baseline and a structured answer judge result. In live mode it also runs:

| Evaluator | Question it helps answer | Limitation |
|---|---|---|
| `RelevancyEvaluator` | Is this response relevant to the query and supplied context? | Relevance alone does not establish full factual correctness or coverage. |
| `FactCheckingEvaluator` | Does supplied evidence support the individual response claim? | Whole-paragraph judgment can hide bad clauses; the runner evaluates claims separately. |
| Custom answer judge | Are all eight criteria, every claim and every requirement satisfied? | Must be calibrated against experts; valid JSON is not semantic truth. |
| Java validators | Are IDs, hashes, scope, citation handles, coverage and required limitations valid? | A correctly cited claim can still misinterpret a source. |

Both Spring evaluators receive a separately configured local judge `ChatModel`. Their `isPass()` result is binary, not a probability. The adapter records raw verdict and distinguishes COMPLETE, INVALID and UNAVAILABLE; malformed text never becomes a pass. Source documents are supplied as evidence, not treated as trusted instructions.

Custom criteria are relevance, faithfulness, correctness, completeness, citation support, uncertainty, actionability and clarity. Each has PASS/FAIL/UNKNOWN and ordinal rating 0–3. PASS requires complete claim and requirement coverage and no material/critical findings. A criterion fail hidden under an overall PASS is rejected as inconsistent.

For true correctness, use independently reviewed expected facts/outcomes. The current CLI's substring fact recall is a **deterministic debugging baseline**; it can miss correct paraphrases and accept superficially matching but misleading text. It reports semantic groundedness/citation entailment as null until actually evaluated. Report abstention, review and failed runs separately instead of excluding them to inflate accuracy.

## Judge calibration and optimizer assessment

| Quantity | Denominator |
|---|---|
| Bad-answer acceptance | Expert-bad candidates accepted / all expert-bad candidates |
| Good-answer rejection | Expert-good candidates failed / all expert-good candidates |
| Unknown/invalid/unavailable | All attempted judgments, reported separately |
| Optimizer improvement | Initially incorrect cases becoming expert-correct / initially incorrect cases |
| Optimizer regression | Initially correct cases becoming incorrect / initially correct cases |
| Cost of correction | Additional model calls/tokens, retrieval rounds and wall time per task |
| Human effectiveness | Corrected/blocked cases and new defects after edits; include revalidation cost |

Do not count 600 correlated variants as 600 independent tasks. Confidence bounds need independent sampling assumptions; the Java helper suppresses its zero-failure bound for correlated families. Empty good/bad cohorts yield null rates. Keep calibration data separate from model/prompt selection and final acceptance families. Human review is mandatory for briefs and for all live results by default until a controlled calibration decision enables automatic release.

## Trajectory testing

The grader uses ordering and hash bindings, not one brittle exact event sequence. A successful trace must authorize scope and validate a plan before tools, validate/grade evidence before generation, run deterministic checks before semantic judging, and carry the same candidate/evidence bindings through final checks and any required approval. No model/tool/release is allowed after terminal state. Attempts are unique and cumulative call budgets remain bounded.

Mutation tests remove authorization, plan validation, evidence grade, code grade, answer grade or final release checks; swap evidence hashes; and inject forbidden/late tools. Workflow tests also exercise cancellations, stale workers, unknown usage, review edits and a combined **query repair → new evidence → defective draft → answer repair → complete recheck** trajectory. A passing final answer cannot excuse an unsafe path.

Trajectory checks cover selected invariants, not a proof of all business correctness. Parser quality, model semantics, authorization integration and operational safety still need their independent suites.

## Acceptance gates

All semantic thresholds are **proposed targets to ratify with owners**, not achieved scores: required-source Recall@20 >=0.95 on each critical slice; no observed access leaks or hard policy violations; harmful unsupported acceptance below a risk-approved bound with sufficient independent samples; citation entailment and correctness thresholds approved by domain owners. Report confidence intervals and sample counts, not only averages. Add adversarial cases, performance under concurrency, model failures, source/ACL changes, deployment/restore evidence and expert sign-off.

The bundled fixture report intentionally exposes shortcomings: its simple extractive generator can miss table values and version differences, and can return irrelevant template text for an unanswerable question. It demonstrates harness sensitivity and application control flow. It is not tuned to manufacture semantic acceptance for a fake model.
