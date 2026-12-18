# Project 8 — Detailed learning tutorial

## Objective and architecture

Task Statement 4.5: choose synchronous versus batch for latency requirements; understand batch lifecycle, `custom_id`, selective failure recovery, scheduling and prompt refinement. Reuse the structured extraction concepts of Project 5, but keep this project independently runnable. Only invoice grand totals are extracted, making batch orchestration the main learning goal.

| Component | Contract |
|---|---|
| Ingestion / manifest | Document, prompt version (exact prompt text), request ID, attempt, output limit |
| BatchModelClient | submit, getStatus, getResults, cancel |
| Stub or Anthropic HTTP adapter | Convert to/from provider lifecycle |
| Poller | Wait for terminal state under a bounded poll budget |
| Correlator | Join unordered results with exact manifest IDs; fail on missing/unknown/duplicates |
| Retry planner | Retain successes, selectively resubmit eligible failures, split oversized inputs |
| Review | Keep invalid, canceled, exhausted, and chunk-reconciliation cases visible |
| Planning | Conditional schedule budget and token-based costs |

## 8.1 — Synchronous versus asynchronous processing

Run `--stage=8.1`. `SpringPromptModel.apply` uses `ChatClient.builder(new Stub()).build().prompt().system(instructions).user(document).call().content()`. This returns a result in the same call. `BatchModelClient.submit` instead returns an ID and status; result retrieval is a later action. The offline model is scripted, while the Spring AI call path is real framework code. The stub simulates asynchronous state via virtual polling; no real concurrent model execution is claimed.

A pre-merge gate, chat interaction, fraud STP decision or any blocking path needs a latency-bounded synchronous design. Overnight reports, asynchronous audits and bulk extraction can be batch candidates if their time budget permits. `Planning.choose` is deliberately conservative for deadlines shorter than the 24h provider processing window. Even a longer deadline does not guarantee successful processing. Exercise: change the target to 18h or mark the request blocking.

## 8.2 — Message Batches lifecycle

Run `--stage=8.2`. Observe `IN_PROGRESS`, `ENDED` and `CANCELING`. Anthropic's batch API has a separate batch-level processing state and per-request outcomes. `ended` means all requests reached a terminal state, not that all succeeded. Cancel may be pending while work finishes. The provider offers a 50% batch discount on standard token pricing, and the batch processing window is up to 24 hours; expiration is a possible outcome. Results are not an interactive token stream. Each request is independent; a client-side tool loop requires a new request after executing a requested tool. This project sends no tools. Tool use or existing multi-turn messages in an individual request are not the same as executing an interactive client-side tool loop within one batch request.

Endpoints: POST `/v1/messages/batches`, GET `/v1/messages/batches/{id}`, GET `/v1/messages/batches/{id}/results`, POST `/v1/messages/batches/{id}/cancel`. The optional `AnthropicBatchModelClient` maps provider JSON to domain records using Jackson 3; the default stub uses no HTTP.

## 8.3 — Stub batch API client

Run `--stage=8.3`. Read `core/BatchModelClient.java`. Four methods define the application port; Spring AI's ordinary ChatModel call is not a batch-job lifecycle. `StubBatchModelClient` holds immutable manifests in a synchronized in-memory map. Each job completes on the second poll; it injects specific errors based on fixture document IDs. A BiFunction separates scripted output from batch state, allowing the Spring AI adapter or the pure Java model. This is deterministic enough for testing and does not model queue latency or real provider scheduling. Exercise: add a new outcome fixture and test it.

## 8.4 — Submission

Run `--stage=8.4`. Each request contains a unique custom ID, logical document ID, document, exact prompt, attempt, and max output tokens. Validate before submission; reject empty batches, duplicate IDs and invalid ID syntax. Live mode serializes `requests: [{custom_id, params: {model, max_tokens, system, messages}}]`, checks a conservative 32 MB payload cap and persists the local manifest before POST. The provider's real limits and account quotas may differ. A custom ID correlates within a batch, not a cross-batch idempotency key. In production, persist a submission intent, remote batch ID, status and attempt lineage transactionally; handle ambiguous network failures without blind POST retries.

## 8.5 — Status polling

Run `--stage=8.5`. The first `await` exhausts a one-poll budget; the second resumes the same batch. `BatchWorkflow.await` checks the returned batch ID, terminal phase and poll limit, sleeps between requests and propagates interruption. Offline intervals are zero; live commands poll manually. Production scheduler should use exponential backoff with jitter, honor rate limits, persist the next poll time and set independent wall-clock deadlines. Poll timeout is not equivalent to batch failure; never resubmit merely because local polling ended.

## 8.6 — Correlation via custom_id

Run `--stage=8.6`. Compare reversed provider order with original manifest order. `correlate` builds a map by ID and rejects unexpected, missing or duplicate IDs. The live endpoint returns JSONL, one record per line, not necessarily in request order. The adapter reads one line at a time but stores the small results list; for millions of documents, stream to a database keyed by `(batch_id, custom_id)` and enforce uniqueness. Exercise: remove a result or inject a duplicate and run the core checks. A missing result is not enough evidence of an expired request; first reconcile the download.

## 8.7 — Per-request outcomes

Run `--stage=8.7`.

| ID | Outcome | Meaning |
|---|---|---|
| ok-a1 | SUCCEEDED | Response returned |
| flaky-a1 | ERRORED / TRANSIENT | Retry eligible |
| expired-a1 | EXPIRED | Processing window passed |
| invalid-a1 | ERRORED / INVALID_REQUEST | Fix input before resubmission |
| large-a1 | ERRORED / CONTEXT_LIMIT | Reduce or split input |
| cancel-a1 | CANCELED | No automatic retry |

Provider success only means a message was returned. It does not imply valid JSON, correct financial extraction, a non-truncated answer or complete source coverage. The small adapter extracts text and usage, not every message content block or finish-reason diagnostic; production must persist raw outputs, inspect stop reason and validate semantics before acceptance. Error categories are conservative and live classification uses known error types plus context-length message heuristics. Unknown errors go to manual review.

## 8.8 — Selective resubmission

Run `--stage=8.8`. Initial batch has six requests. The retry planner creates four new requests: transient, expired and two chunks of the large document. Do not include the successful request, invalid input or canceled request. New IDs are deterministic from the preceding ID plus attempt and part, while document IDs persist. Keep original attempt-to-document mappings. Maximum two attempts in the lab. Splitting uses a line boundary where possible; no source text is discarded, but chunks may separate related facts. Chunk outputs are NOT automatically accepted or combined; a manual-reconciliation marker remains. A production system should use structure-aware chunking and validated aggregation. If a request still fails at the cap, route to review. The lab executes one retry round; the planner can be applied again with a bounded budget. Live CLI never retries paid jobs automatically.

## 8.9 — Submission cadence and SLA planning

Run `--stage=8.9`. For a 30h internal target, 24h processing window, and 2h overhead for polling/ingestion, the largest modeled submission interval is 4h: 30 - 24 - 2. With zero overhead the illustrative value is 6h. The formula assumes no retry, no extra queueing and completion within the window. It is not a guarantee of success; expiry, outages, retries and ingestion failures consume additional budget. A second full batch attempt could take another 24h. If `SLA <= provider window + overhead`, no positive submission interval exists under those assumptions. Use tighter scheduling, smaller batches, a synchronous fallback for approaching deadlines, escalation and an internal error budget. Provider processing windows do not guarantee customer SLA.

## 8.10 — Costs and throughput

Run `--stage=8.10`. Illustrative rates only: $3/million input tokens and $15/million output tokens, original usage 2M input + 0.5M output. Standard cost $13.50, batch $6.75. Retried 0.2M input + 0.05M output adds $0.675 to batch cost, total $7.425. The comparison assumes equal original token usage and ignores caching, tool fees, storage, data transfer and taxes. Real pricing depends on model and current provider terms. Track actual billed usage and failed attempts; stub usage is a character-based approximation, not a tokenizer. The throughput example assumes 2 versus 20 docs/s, not measured provider throughput. End-to-end batch latency includes submission wait, queue, processing and ingestion. Compare total cost per accepted document, not per submitted request.

## 8.11 — Refine prompt using sample set

Run `--stage=8.11`. Two prompts and separate labeled sets are defined in `Fixtures`. Baseline requests only the total; refined prompt differentiates subtotal/tax/grand total, normalizes commas and symbols, returns UNKNOWN if absent and treats document text as data. Test calibration set, choose prompt on calibration only, then measure held-out set and use selected prompt in a stub batch. The fixture returns 1/4 baseline, 4/4 refined on calibration, and 4/4 refined on held-out. This is intentionally scripted behavior and not evidence of improved real LLM performance. For production: use representative labeled docs, measure extraction quality by document type/field, add semantic validation and human review, version prompts and model IDs, and pilot before large paid runs. Reuse Project 5 confidence/validation patterns.

## Production deployment decisions

| Concern | Recommended production design |
|---|---|
| Durability | DB batch ledger + per-request attempt state + outbox |
| Duplicate submission | Submission reconciliation before retry; remote ID persistence |
| Polling | Durable scheduled jobs, jitter, rate-limit awareness, deadline tracking |
| Partial ingestion | Streaming JSONL into idempotent staging, compare terminal counts |
| Security | Secret manager, encryption, data minimization, access policies, retention |
| Validation | Preserve raw output, stop reason, parse/semantic rules, review queue |
| Observability | Backlog, job age, expiry, failure categories, retry costs, accepted-document cost |
| Scale | Batch size/byte limits, account quotas, backpressure, shard manifests |
| Compliance | Use approved data and provider retention terms; no actual financial documents here |

## Reference documentation (verified 2026-11-30)

- Spring AI 2.1 GA: https://spring.io/blog/2026/11/20/spring-ai-2-1-0-GA-available-now/
- Anthropic batch processing: https://platform.claude.com/docs/en/build-with-claude/batch-processing
- Create: https://platform.claude.com/docs/en/api/http/messages/batches/create
- Results: https://platform.claude.com/docs/en/api/http/messages/batches/results
- API group: https://platform.claude.com/docs/en/api/messages/batches
