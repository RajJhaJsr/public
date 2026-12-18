# Golden datasets and continuous evaluation

## Source of truth

`src/main/resources/evaluation/golden-cases.jsonl` is the executable dataset; `evaluation/datasets` retains its editable source. The `GoldenEvaluationService` runs the actual generator/evaluator/optimizer implementations currently configured, returns per-case results and aggregates. Fault-injection tests live under `src/test`.

## Required expansion for serious model validation

1. Human-label at least several hundred representative payment cases, including hard negative examples.
2. Split calibration, prompt-development and held-out release sets.
3. Stratify by payment rail, status, amount category, requested operation, missing data, conflict type and language.
4. Measure generator first-pass quality separately from judge accuracy and optimizer improvement.
5. Track revision regression rate (new unsupported claims created), false-accept, false-reject and reviewer override rates.
6. Run multi-turn evaluation conversations, including follow-ups, topic shifts and delayed status updates.
7. Compare configurations on the same frozen datasets; reject any release that regresses critical segments regardless of aggregate improvement.

## Core metrics

| Metric | Formula/interpretation |
|---|---|
| Final acceptance | Accepted / total |
| First-pass pass | Accepted with 0 revisions and 0 extra fetches / total |
| Correction success | Initially failing cases later accepted / initially failing cases |
| Judge false accept | Bad gold-labeled outputs accepted / all bad-labeled outputs |
| Judge false reject | Good gold-labeled outputs rejected / all good-labeled outputs |
| Revision regression | Previously correct claims made wrong after revision / revisions |
| Review ratio | Human-reviewed / total |
| Cost per accepted response | Generator + judge + optimizer + provider token cost / accepted |
| P95 latency | 95th percentile end-to-end |

## Critically important

The demo judge is **a deterministic scripted fixture**. It is useful for testing branching, **not** for reporting LLM-as-a-judge accuracy. Run live model trials and human-label them before reporting any quality claims.
