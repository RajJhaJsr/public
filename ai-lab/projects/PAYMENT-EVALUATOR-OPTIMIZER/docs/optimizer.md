# Evaluator–Optimizer and corrective fact retrieval

## Core state machine

| Condition | Action | Consequence |
|---|---|---|
| All validated and graded | ACCEPT | Publish answer |
| Correctable validation error | REVISE | Optimizer repairs current draft; revalidate |
| Missing available facts | FETCH_MORE | Call authorized exception API; regenerate and reevaluate |
| Unknown/unsupported answer | ABSTAIN | Return no fabricated claim |
| Uncorrectable conflict | HUMAN_REVIEW | Open persisted human case |
| Model judge unavailable | HUMAN_REVIEW | Fail closed |
| Deadline/attempt budget exceeded | HUMAN_REVIEW | Stop looping |

## What revision means

The optimizer is **not tuning the prompt for future users**. It edits the **candidate answer for the current request**. It must receive the unchanged authorized evidence snapshot, prior draft and specific error messages. Every new candidate is untrusted until checked again.

## Difference from query rewrite

FETCH_MORE in this project uses a conventional exception-details API. No embeddings, semantic search or query rewriting are necessary. In a future RAG system, the same corrective action might trigger query rewriting and retrieval instead of fetching structured API fields.

## Bounded behavior

The initial project allows 2 revisions and 1 additional fact fetch. The workflow checks total elapsed time between stages; use model transport/read timeouts for enforceable latency, since a blocked external call may outlive an application deadline.

## Hot-path sizing

| Scenario | Generation calls | Judge calls | Optimization calls | Extra fact lookups |
|---|---:|---:|---:|---:|
| Valid first draft | 1 | 1 | 0 | 0 |
| Deterministic validation fails once | 1 | 1 | 1 | 0 |
| Missing evidence | 2 | 2 | 0 | 1 |
| Repeated failures | Bounded | Bounded | Bounded | Bounded |

These are representative counts, not commitments; `validateSchema()` may make additional format-repair calls. Real judge evaluations should be selectively enabled once their benefit and latency are measured.
