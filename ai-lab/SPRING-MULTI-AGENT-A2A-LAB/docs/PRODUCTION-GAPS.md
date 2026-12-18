# Runtime guarantees and production gaps

This is a learning application with real transport and meaningful failure tests. It is not a production deployment template. The deliberate simplifications below keep the concepts inspectable.

| Concern | Implemented here | Production extension |
|---|---|---|
| Context minimization | Explicit role-specific records; unknown fields rejected; privacy tests | Enforce field classification and tenant/subject authorization at source adapters |
| Authentication | None; server binds `127.0.0.1` | Workload identity/mTLS or OAuth, user-to-service delegation, scoped tokens |
| Task authorization | None; one local trusted operator | Bind task/context ownership to authenticated identity; enforce on send/get/cancel/history |
| Endpoint control | Two configured addresses; card endpoint/version/skill must match; redirects disabled | Managed registry, TLS verification, service egress policy and DNS/network safeguards |
| Concurrency | Separate bounded coordinator/delegation/worker pools | Tune from load tests; per-tenant admission control and fair queuing |
| Deadlines | Shared deadline in WorkOrder; bounded HTTP requests and fan-in; cooperative checkpoints | Clock-skew policy, deadline propagation through every downstream tool, queue budget and SLO monitoring |
| Model limits | One call per phase; finite requested output; HTTP timeout; no model retry | Provider concurrency quotas, budget accounting, measured token estimates, cancellation support |
| Idempotency | Same request/message ID plus same body returns existing record; changed body rejected | Durable unique keys, transactional updates, explicit retention and business idempotency for every side effect |
| Durability | In-memory state only | Database task/run store, optimistic locking, persisted events and resume/recovery strategy |
| Partial failure | Branch failures become typed results; available findings retained | Retry policy per failure class; circuit breakers and bulkheads per dependency |
| Cancellation | Best-effort remote cancel; late terminal overwrite prevented | Persist cancel intent; propagate to tools; distinguish acknowledged cancellation from unknown outcome |
| Completeness | Required checks derived from original objective | Versioned domain-specific acceptance policy and mandatory-source rules |
| Reconciliation | Compare shared delivery state; expose conflict and both provenance references | Source authority/freshness hierarchy; bounded refresh/recheck; structured claim reconciliation |
| Human approval | Report always requires human review; no action tool exists | Authenticated review UI, separation of duties, approved action records and idempotent execution |
| Observability | Per-run event sequence, IDs, status, propagated trace header | OpenTelemetry spans/exporter, metrics, alarms, redaction and sampling policies |
| Storage growth | Maps capped at 500 records; admission rejects at capacity | Retention/expiry jobs, audit archive, storage quotas and capacity monitoring |
| Protocol | Real A2A 1.0 discovery/send/get/cancel subset; SDK interoperability tests | Maintained full integration and broader protocol-conformance testing |
| Evaluation | Deterministic fixtures, trajectory tests, SDK and provider contract tests | Expert-labelled cases, live-model regression, groundedness, usefulness and policy-violation metrics |

## What a timeout does and does not mean

Default demo run budget: 2,500 ms, starting when the coordinator accepts a run. Individual gateway requests use the smaller of remaining time and 800 ms. Poll spacing is 50 ms. Remote cancellation has a separate maximum 250 ms attempt. The coordinator allows a 500 ms fan-in cleanup margin before marking remaining branches timed out.

These are teaching values, not measured production SLOs. A process can pause under CPU/GC pressure, clocks can differ, and network cancellation is not guaranteed. The live launcher uses a 60-second run budget. Planning/explanation model calls have a 15-second read timeout; cancellation is cooperative, so they may continue until the transport returns. Late specialist model responses are discarded at the next checkpoint.

Do not claim a hard real-time guarantee or exactly-once processing from these controls. Also do not assume three parallel agent calls imply three parallel generations on one local model server.

## Retry choice

The lab polls task status but does not automatically retry failed generation or dispatch calls. If `SendMessage` times out before the task ID arrives, the coordinator cannot know whether the server accepted it. The remote work carries its own deadline. The application implements message deduplication so a carefully designed retry can reuse the same logical message ID, but this example does not silently retry uncertain dispatch.

For production, distinguish transient connection/503 failures, permanent validation failures, domain input-required states and unknown side-effect outcomes. Retry only operations with a defined idempotency contract, within a remaining budget, with jitter. A generic retry around the whole workflow can duplicate work and business actions.

## Persistence without Temporal

Temporal is not required for the lesson. A database-backed state machine can support this shape of workflow:

| Table | Example columns |
|---|---|
| `investigation_run` | `run_id`, tenant/user, objective, state, deadline, row_version |
| `delegation` | `run_id`, skill, message_id, remote_task_id, remote_context_id, outcome |
| `finding` | delegation ID, schema version, source references, snapshot version, payload |
| `run_event` | run ID, sequence, event, timestamp, safe attributes |
| `request_dedup` | authenticated scope, request key, body hash, run ID, expiry |
| `outbox` | event ID, payload, attempt, delivery state |

Use transactions to persist a state change and its dispatch intent together, then deliver through an outbox. Resume unfinished runs from persisted state, compare optimistic versions, and make replay semantics explicit. Add leases/heartbeats for worker ownership. Those capabilities are **not implemented** here. If workflows expand to long-lived approvals, compensation and frequent recovery, a durable workflow engine may reduce the amount of custom runtime code you own.

## Security boundaries to retain

The model cannot add new remote destinations, change required checks, issue refunds or send customer messages. Source data and user text are treated as untrusted prompt content. However, prompts alone are not a security boundary, and unverified model prose can still be misleading.

Keep side effects behind explicit authorization and idempotent command handlers. Never infer approval from a generated recommendation. Validate all returned artifacts, including those from an internal agent. Apply access control again when fetching evidence; a context ID is not a permission token.

Both specialists share the same packaged JAR for ease of learning, and the fixture resources are included in it. Code paths read their own source data, but this is not strong secret isolation between deployments. Production separation requires distinct credentials, accessible datasets and deployment boundaries.

The lab checks body size after decoding/receipt rather than enforcing a streaming network byte limit. Use a proxy/container request limit and a bounded response decoder in a shared deployment. The in-memory trace and history are intentionally small; avoid storing raw prompts, secrets or full customer conversations in production telemetry.
