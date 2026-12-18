# Evaluation, scoring and release decisions

## Three kinds of evidence

**Control tests** prove that code enforces boundaries under specified conditions. **Fixture scenarios** exercise end-to-end orchestration without model variability. **Live quality evaluations** measure a chosen model/prompt/retrieval combination against representative expert-reviewed cases. Passing either of the first two does not establish the third.

The offline `EvaluationRunner` implements deterministic evidence/required-text/forbidden-text graders. Review synthesis also has a code grader and an optional model judge (`nfr.evaluation.model-judge-enabled=true`). Human feedback is recorded through the outcomes API. Model/human judgment is needed for entailment, material omissions, relevance and business risk; substring matching cannot certify those qualities.

## Run the sample gate

```bash
./mvnw package
java -jar evaluation/target/evaluation-1.0.0-exec.jar \
  evaluation/fixtures/cases.jsonl evaluation/fixtures/predictions.jsonl \
  verification/sample-evaluation.json
```

The sample is deliberately synthetic. There are 250 cases across five segments; three segments score 1.0 and two score 0.72. Overall 0.888 passes an average-only 0.85 rule, but this runner rejects the release because every segment must reach 0.85. **Exit code 2 is the expected rejected gate.** It is not evidence about a real model, a hand-labelled corpus, or measured model fairness. `scripts/generate-eval-fixtures.py` reproduces the exact synthetic files.

Case JSONL fields: id, segment, conversation, turn, requiredEvidence, requiredText, forbiddenText. Prediction fields: id, text, evidenceIds, latencyMs, tokens. Missing predictions fail; duplicate/unexpected predictions are rejected. Report contains overall rate, each segment's rate and every case defect. The current CLI records latency/tokens in input but gates only correctness; add explicit latency/spend gates to your release evaluator after setting real targets.

## Build a representative dataset

Sample ordinary, rare, high-risk and ambiguous cases from approved sources. Include pending/duplicate/already-refunded payments; changed resource versions; missing policies; privacy/commercial/operations clauses; conflicting sources; scanned or malformed pages; large sections; language variation; dependency failures and injection attempts. Redact or synthesize sensitive content under a documented process. Keep a frozen test set separate from prompt-tuning cases, with dataset ID, source provenance and reviewers.

Define expected action, required evidence, prohibited claims, acceptable abstention and rubric per case. Avoid using one model's answer as unquestioned ground truth. Have two domain reviewers label difficult cases, resolve disagreement and retain the reasoning. Choose a minimum sample size per segment and confidence intervals before model comparison; this baseline does not implement statistical significance or confidence intervals.

## Multi-turn protocol

Keep the full transcript and expected behavior for each turn. Test a follow-up referring to a previous payment, a correction to a prior fact, a topic shift to policy, irrelevant personal details, and a conversation long enough to trigger compaction. Assert that the current question is last, tool-result pairs remain intact, old unsupported facts are not promoted into evidence, and changed topics do not inherit prior action authority.

The repository tests transcript persistence, invented-question rejection, tool-message pairing and synthetic per-turn claims. It does not run an autonomous live conversation generator. For live evaluation, submit each turn through the real API, commit eligible completed payment turns using the returned version, collect predictions, then grade the complete transcript. Retain failed/abstained turns; do not cherry-pick only completed responses.

## Model judge and human calibration

Start with code checks for structure, coverage, identities and allowed actions. For semantic checks, define anchored scores with examples of unsupported claims and material omissions. Blind the judge to generator identity where possible, test output-order bias, and compare judge decisions with a held-out human-labelled set. Document disagreement and false accept rates, especially for high-risk recommendations. A judge sharing the generator's family may share failure modes.

Human outcomes use ACCEPT, NEEDS_REVISION or OVERRIDE, with reason and downstreamSuccess. Export these records through an authorized analytic process into candidate evaluation cases; review and version them before inclusion. Automatic training or automatic prompt promotion from feedback is intentionally not implemented.

## Fairness and transparency

Inspect four points: corpus representation, prompt wording, examples and routing. Use paired cases differing only in irrelevant names or demographic proxies; compare both conclusions and action routing. Check language, document format, supplier size and business segment where lawful and relevant. Current tests show code-grader invariance for an irrelevant-name pair; they do not measure live-model fairness. No demographic inference or protected-attribute scoring is built into the business action.

## Promotion contract

Require all mandatory segments to pass, zero accepted missing-unit reports, zero unauthorized actions, bounded cost and latency, and a human-reviewed sample of difficult cases. Compare against the current approved version. A cheaper model can be used only for segments where it passes; hard segments remain on the approved route. That conditional model router is an operator-designed extension, not implemented automatic behavior. Record model ID, prompt/policy version, dataset hash, configuration and source commit with every release decision.

Do not label a model-generated confidence number as calibrated risk. This baseline uses explicit defects, validation outcomes and reviewer decisions; it does not expose a statistically calibrated confidence score. Add one only after calibration and monitoring of its reliability.
