# Evaluator architecture

## Grading ladder

1. **Deterministic**: status equality, settlement boolean, existence of evidence references, no ETA claim when confirmed ETA is null, typed output validation.
2. **LLM semantic**: relevance, groundedness, completeness and clarity, plus structured actionable failures.
3. **Human**: persistent review of conflicting or insufficient information and unresolved high-risk outputs.

## Separation

- Generator prompt: how to answer customers from verified facts.
- Judge prompt: identify unsupported claims/omissions; no rewriting.
- Optimizer prompt: modify only a failed candidate using the judge and validator feedback.
- The local profile can configure different generator and judge model names/URLs.

## Built-in Spring AI evaluators

`SpringAiBaselineEvaluators` wraps actual `RelevancyEvaluator` and `FactCheckingEvaluator` for **explicit reviewer-triggered offline comparison**, via `POST /api/v1/evaluations/builtin` in local mode. Fact-check material *claims*, not just a long answer summary. Their boolean checks are baseline tests; the production workflow needs richer action+score feedback, so its runtime judge is `SpringAiModels.JudgeImpl`.

## Rubric and semantic policy

| Dimension | Initial minimum (demo policy) | Failure |
|---|---:|---|
| Relevance | 0.75 | Doesn't address actual question |
| Faithfulness | 0.90 | Unsupported statements contradict authoritative facts |
| Completeness | 0.80 | Omits required known details |
| Clarity | Observed but not a hard gate | Hard to understand or ambiguous |

**These are starter thresholds, not validated production thresholds.** Scores must be finite, inside [0,1], and interpreted as *rubric results* rather than calibrated probabilities. Human-labeled tests must measure false accepts, false rejects and segment performance before runtime gating is approved.

## Important caveats

- A reference to an existing evidence ID does not prove its text supports an assertion; semantic fact-checking is still necessary.
- For a malformed output, Spring AI schema correction can add hidden model calls. Record token/cost usage and configure global budgets if using it in a hot path.
- An independent judge model reduces correlated failure but does not guarantee objective truth.
- Never allow judge recommendations to override Java policy/ACL checks.
