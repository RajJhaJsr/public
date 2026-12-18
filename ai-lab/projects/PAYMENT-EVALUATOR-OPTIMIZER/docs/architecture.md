# System architecture

## Goal

Demonstrate an Evaluator–Optimizer workflow over **authoritative structured payment facts**, without RAG. Correction is applied to the **current response**, not the system prompt or training weights.

## Runtime component contracts

| Component | Interface / class | Owns |
|---|---|---|
| API | `ApiController` | Request validation, demo principal, idempotency key, polling |
| Execution state | `ExecutionStore` | DB state, attempts, reviewer decisions, feedback |
| Durable queue (single-node) | `ExecutionWorker` | DB claim, scheduled polling, restart requeue |
| Orchestration | `CorrectiveWorkflow` | Bounded sequence and shared budgets |
| Business evidence | `EvidenceProvider` | Principal-scoped lookup and optional second fact fetch |
| Generator | `Generator` | First response from question plus authoritative evidence |
| Deterministic grader | `PaymentAnswerValidator` | Status, settlement, ETA and evidence-id invariants |
| Semantic judge | `Judge` | Relevance, faithfulness, completeness, correction feedback |
| Quality policy | `QualityGate` | Code-owned routing, score gates and hard blocker precedence |
| Optimizer | `Optimizer` | Revised candidate based on explicit feedback |
| Human reviewer | `ExecutionStore.reviewDecision` | Operator acceptance/rejection of a corrected response |

## Synchronous flow

1. Controller inserts `QUEUED`, keyed by principal-scoped idempotency key.
2. Worker claims `QUEUED -> RUNNING` via an atomic SQL compare-and-set.
3. Backend checks `principalId` and returns versioned `PaymentFacts`.
4. Generator produces typed `Draft`.
5. Validator checks the DTO. Blocking defects skip the semantic judge and go to optimizer if repairable.
6. Judge returns `JudgeReport`. The code-owned gate chooses `ACCEPT`, `REVISE`, `FETCH_MORE`, `HUMAN_REVIEW`, or `ABSTAIN`.
7. On revision, run validator and judge again. On fetch, retrieve authorized exception facts and regenerate.
8. Persist final state and all intermediate events. No draft reaches the API as an accepted response before validation.

## Asynchronous flow

Same steps, but the submission returns `QUEUED`. A scheduled worker processes it later. `RUNNING` executions are requeued on a single-instance restart, because the workflow only reads backend facts and generates text; there are no financial side effects. **This is NOT a distributed leased-worker implementation.** When adding replicas use database leases or a durable workflow engine.

## Boundaries

- Generator and judge are independent **Java interfaces**, implemented by deterministic fixtures or distinct Spring AI `ChatClient`s.
- `QualityGate` cannot be overridden by `JudgeReport.recommendedAction`.
- Evidence cannot be invented by model text: `PaymentAnswerValidator` checks supplied evidence IDs.
- There is no auto-execute refund/payment tool in this project.
- Source `version` binds the facts read during one workflow, and extra fact retrieval rejects incompatible snapshots.

## Why a custom explicit loop?

The core exercise is **quality-driven branching**, not a generic tool-calling loop. A straightforward Java orchestrator makes retries, budgets, audit, fact retrieval and review requirements inspectable, independently unit-testable and deterministic.

## Production upgrade path

Implement authenticated identity, encrypted evidence store, official payment API integration with strict read permissions, multi-instance lease, a proper queue, network timeouts, transactional event/outcome writes, schema migrations, dashboards and calibrated eval policies.
