# Production NFR guide: Spring AI business applications

This guide explains the controls in this repository, the failures they address, and the operational work required before deployment. Read it alongside the implementation: each section names the responsible classes. The examples are payment investigation and supplier contract review; financial mutations use a local business-system simulator.

## 1. What “production grade” means here

An agent must preserve business correctness when its model is wrong, a worker disappears, an external operation times out, or a human responds much later. A fluent response alone is not success. Success means a permitted, evidence-supported result, an authorized business outcome, and enough durable evidence to investigate it afterwards.

| Layer | Implemented responsibility | Acceptance still required in your environment |
|---|---|---|
| Application | State transitions, bounded agent loop, access checks, idempotency, audit, budgets, coverage, review and feedback. | Domain owners approve the actual rules and integrations. |
| Execution | Temporal Activities/child workflows, retries, timers, cancellation and replay tests. | Validate the chosen Temporal deployment, persistence, mTLS and worker rollout policy. |
| Data | SQL schema, transactions, optimistic concurrency, versioned evidence and trace propagation. | Exercise PostgreSQL backup/restore, privileges, encryption, retention and HA. |
| Model | Spring AI native tool messages, structured output checks, optional model judge and offline scoring. | Evaluate actual models on representative, reviewed business data. |
| Operations | Metrics, alert examples, deployment manifests, failure tests and runbooks. | Measure SLOs under realistic load, scan dependencies/images and rehearse incidents. |

“Implemented” and “validated under production load” are separate claims. The validation report records the former checks actually run and the latter work that remains environment-specific.

## 2. Execution and trust boundaries

| Boundary | Input | Output / owner |
|---|---|---|
| HTTP API | Bearer JWT, typed business request, idempotency key. | Tenant-scoped authorization, admission limit and a durable queued run. |
| SQL transaction | Run + budget + initial audit event. | An outbox command commits atomically with the run. |
| Outbox dispatcher | Leased command with W3C trace context. | Starts/signals/cancels the identified Temporal Workflow; duplicate delivery is expected. |
| Workflow | Recorded activity results, signals and deterministic time. | Chooses the next durable step and enforces step/approval limits. |
| Model Activity | Scoped tools, source evidence, prompt version and context window. | One native model response; it never executes tools internally. |
| Tool Activity | Model-proposed name/arguments plus trusted RunInput. | An allowlisted, authorized operation and recorded evidence. |
| Business action | Exact proposal, independent approval, current resource version. | Idempotent domain mutation with an authoritative result. |

`AgentWorkflowImpl` contains the loop; `SpringAiModel` makes one provider call. `ToolCatalog` dispatches tools. `PaymentLedger` owns the simulated refund transaction. `ReviewWorkflowImpl` coordinates specialist child workflows and synthesis.

The model cannot select a tenant, reviewer, arbitrary URL or unrestricted mutation tool. Those values come from authenticated application state. A suggested refund becomes a proposal; the mutation is not present in the model's tool registry.

## 3. Pattern selection and avoiding unnecessary agents

| Business need | Implemented pattern | Why |
|---|---|---|
| Explain approved policy | `AnswerApi`, one model call with retrieved evidence and zero tools. | A bounded augmented-LLM task. |
| Read payment status | `PaymentRouter` → authoritative lookup. | A known fact does not need a model. |
| Investigate an uncertain cause | `AgentWorkflowImpl` model/tool loop. | The next evidence request depends on findings. |
| Obtain independent payment evidence | Parallel tool Activities for settlement observations and policy. | Work is independent and can run concurrently. |
| Apply a remediation | Explicit proposal → approval → revalidation → execution workflow. | Business prerequisites are known and enforced in code. |
| Review a document package | Ingestion → specialist workers → coverage gate → synthesis. | Independent work needs isolated context and complete accounting. |
| Improve a draft report | Code grade, optional model grade, bounded revision. | Quality is partially verifiable and revisions have a stopping rule. |

Routing is driven by trusted request types and deterministic section classification. The supplied keyword section classifier is a transparent baseline, not a trained classifier. Its limitations belong in the evaluation dataset.

## 4. Reliability: three different retry mechanisms

| Mechanism | Trigger | What repeats | Limit / example |
|---|---|---|---|
| Infrastructure retry | Network error, transient dependency failure or missing Activity acknowledgement. | The failed Activity. | Three Activity attempts; recorded successful Activities are reused on replay. |
| Agent continuation | The model needs more evidence. | A new model turn and approved tool calls. | Eight payment model turns, twelve tool calls. |
| Quality revision | The report fails its grading rubric. | Drafting with explicit defects. | At most three report drafts. |

They must not multiply invisibly. The Spring AI retry property is set to one; Temporal owns orchestration retries. Review the selected provider SDK's retry behavior before rollout, because provider-specific retries can create additional billable attempts below the Activity boundary.

`AgentActivitiesImpl` marks policy denial, invalid contracts and exhausted budgets as non-retryable failures. Retrying those would repeat an invalid operation. A temporarily unavailable read tool can return a typed failure to the agent after infrastructure retries, allowing escalation rather than invented evidence.

An entire agent run is not wrapped in one large Activity. Separate model/tool boundaries preserve completed work. `model_results` additionally caches a completed model step by step identity and input hash, covering the narrow case where the result was stored but the Temporal acknowledgement was lost.

This is still not a universal exactly-once guarantee. If an external model or business service completed before any durable result was recorded, a retry may contact it again. Business effects need receiver-side idempotency.

## 5. Idempotency, consistency and the transactional outbox

`RunStore.submit` serializes admission per tenant, checks the idempotency key and canonical payload hash, and writes the run, budget, audit head/event and outbox command in one transaction.

| Failure | Expected behavior |
|---|---|
| HTTP response is lost after commit | The caller retries the same key and body and receives the same run ID. |
| Same key is reused with different input | HTTP 409; the original operation remains authoritative. |
| Database transaction fails | Neither a half-created run nor an orphan outbox command is accepted. |
| Workflow starts but outbox acknowledgement is lost | Delivery repeats; Temporal rejects the duplicate workflow ID, and the dispatcher treats it as already delivered. |
| Signal delivery fails | The recorded approval remains in SQL; outbox retry delivers it later. |
| Delivery exhausts ten attempts | Command enters `DEAD`; an operator can inspect and redrive it. |

Outbox leasing has a one-minute lease and compare-and-set ownership. It is an at-least-once delivery mechanism. Worker overlap after a lease expiry is possible, so command handlers must remain idempotent. `request_key` is unique within a tenant; the runtime does not rely on a process-local cache for correctness.

The simulated refund combines payment-version comparison, action-key insertion, payment update and audit recording in one SQL transaction. An external payment-service adapter must enforce the same operation key at the receiving service. Merely putting an HTTP call inside a SQL transaction does not make that call atomic with the database.

## 6. Timeouts, cancellation and stopping

| Control | Default | Enforcement point |
|---|---|---|
| Request body | 1 MiB | Servlet filter before deserialization. |
| User question | 4,000 characters for investigation; 512 for policy retrieval. | API validation. |
| Model wait | 20 seconds | Bounded executor future. |
| Activity execution | 30 seconds for agent Activities. | Temporal start-to-close timeout. |
| Activity total scheduling/retry window | 90 seconds | Temporal schedule-to-close timeout. |
| Tool requests in one response | 4 | Model gateway validation. |
| Repeated identical tool signature | 2 | Workflow no-progress guard. |
| Payment automated investigation | 300 seconds, checked between steps. | Workflow deterministic clock. |
| Human approval | 600 seconds | Durable Temporal timer. |
| Review parallelism | 4 child workflows per batch. | Input validation and orchestrator batching. |
| Report revision | 3 drafts | Review workflow. |

The automated-run deadline is checked at safe step boundaries. An in-flight Activity can finish after that boundary; the overall elapsed ceiling therefore includes the bounded outstanding operation. Human waiting has its own budget. A future timeout or interruption does not prove an external provider stopped computing or billing.

Cancellation is durable. The workflow records its cancelled projection through a detached cancellation scope. `WorkflowReconciler` repairs active SQL projections after server-side timeout, termination or cancellation bypasses normal cleanup. It never infers success from a failed status query. The service must be available again for reconciliation to proceed.

## 7. Budgets and cost control

`BudgetLedger` reserves token and cost units under a database row lock before each model attempt. Concurrent workers cannot independently spend the same remaining allowance. Child workers charge the parent review's ledger, not unrelated per-worker allowances.

Reservation identity includes the logical step and Activity attempt. An ambiguous failed attempt remains charged. Successful calls settle to returned token usage; missing usage remains conservatively reserved. A completed, input-identical model step is reused without another provider call.

The configured default rate of five micro-USD per token is an **illustrative planning rate**, not a provider price claim. Populate an approved rate configuration and include input, output, cache and provider-specific billing differences before using the estimate for financial reporting. The current single-rate ledger is intentionally conservative and simple.

This is an admission control, not an exact invoice cap. Usage can differ from reservation, and providers may bill failed or retried requests. Billing reconciliation and per-provider rate cards are operational responsibilities. Never silently downgrade a difficult case because its expensive path exhausted the budget; stop/escalate or use a previously evaluated routing policy.

## 8. Concurrency, backpressure and capacity

| Resource | Bound | Consequence under saturation |
|---|---|---|
| HTTP threads | 40, accept backlog 50 | Prevent unbounded thread growth. |
| JDBC pool | Maximum 12, connection acquisition 3 seconds. | Database pressure becomes visible instead of indefinitely blocking. |
| Model executor | 4 threads, queue 4. | Excess work is rejected and follows the bounded Activity failure policy. |
| Temporal Activities | 12 concurrent per worker process. | Queueing occurs in Temporal. |
| Worker Activity rate | 20 starts/second per worker process. | Local throughput ceiling. |
| Tenant active root runs | 20 | New runs receive 429. |
| Tenant admissions | 60/minute fixed window | Excess admissions receive 429 with Retry-After. |

Provider quotas are commonly global while these executor limits are per process. Multiplying replicas multiplies local concurrency and Activity rate. Allocate a provider quota across applications/replicas, or add a shared quota gateway before raising the HPA maximum. CPU-only autoscaling is an example baseline; production worker scaling should consider task-queue delay, provider limits and database saturation.

Fixed-window admission can allow a burst across a minute boundary. Replace it with a shared token bucket when smoother traffic shaping is required. Database time defines the window, avoiding application-clock disagreement. Expired rate buckets are cleaned by the reconciler.

The model circuit breaker opens after at least five calls when the failure rate reaches 50% in its ten-call window, then permits recovery attempts after twenty seconds. Its state is process-local; it reduces pressure but is not shared provider health.

## 9. Authentication, authorization and human approval

JWT verification checks signature, issuer, audience, expiry, subject and tenant shape. Development uses a generated HMAC secret. The production profile requires OIDC, PostgreSQL, live model mode, disabled fixtures and TLS to Temporal.

| Scope | Capability |
|---|---|
| `investigate` | Read scoped payments, start investigations, cancel authorized runs and use payment sessions. |
| `review` | Review supplier material, read audit evidence and submit business feedback. |
| `approve` | Approve an exact pending payment proposal. |
| `operate` | Management endpoints, approved knowledge ingestion and dead-letter redrive. |
| `policy.read` | Read-only MCP policy service access. |

Tenant identity is taken from the verified JWT, never a request body or model argument. Query paths use the tenant predicate. Tenant-scoped collaboration is the current authorization granularity; add case/department ownership predicates for a deployment that needs finer access control. Do not assume an unguessable run ID is authorization.

Approval is bound to a hash of the run, tenant, payment identity/version, amount, currency, action and policy version. The requester cannot approve their own proposal. The first recorded approval wins. Changing the proposal or underlying payment invalidates authorization; the executor rechecks the current state.

`NEEDS_REVISION` and `OVERRIDE` stop the proposed mutation. An override does not give the reviewer a free-form code-execution or unrestricted action channel. A changed action needs a new validated proposal and approval.

## 10. Tool security and prompt injection

Documents, retrieved text and remote tool results are untrusted content. Prompt instructions ask the model to treat them as evidence, but the effective security boundary is code:

1. `ToolCatalog` advertises only tools permitted for the domain and rejects any requested name outside that set.
2. `LifecycleHooks.beforeTool` checks the required scope and argument size.
3. Tool callbacks receive trusted `RunInput` through `ToolContext`; the model cannot change the tenant or bound payment.
4. Writers and judges have no tools. Financial mutations are outside the model's tool registry.
5. Tool results and model outputs have size and contract checks; final citations must refer to available evidence.

The fixed MCP endpoint/tool name prevents model-directed URL selection and tool discovery. MCP authenticates with a service identity. Local development uses a short-lived fixed token; the client-credentials supplier refreshes deployment tokens ahead of expiry. Tokens and client secrets do not enter workflow payloads or model prompts.

The MCP server supplies generic example reference policies. Tenant-specific business policy belongs in the tenant-filtered knowledge store or an appropriately scoped service. Citation existence alone does not establish factual entailment; semantic evaluation remains necessary.

## 11. Auditability, privacy and reconstruction

`audit_events` is separate from ordinary logs and traces. Every run has an ordered hash chain. Writes lock its head, assign a sequence, record the previous hash and produce a new hash. Event IDs make replayed audit writes idempotent. Tests detect payload modification and deletion of the tail relative to the retained head.

| Evidence category | Recorded information |
|---|---|
| Request | Actor, tenant, resource, prompt/policy versions, question and pinned evidence. |
| Model | Model identifier returned by provider, output, native tool requests, token usage, finish reason, latency and trace ID. |
| Tool | Proposed name/arguments, bound resource, result/evidence IDs and failures. |
| Authorization | Proposal hash, independent reviewer, decision and reason. |
| Action | Operation key, validated proposal, reviewer and authoritative simulator result. |
| Outcome | Accept/revise/override, edited output reference, reviewer reason and downstream success. |

Prompt/model versions and evidence snapshots reconstruct the recorded decision. They do not guarantee byte-identical output from a new inference. Some providers expose an alias rather than an immutable model revision; record this uncertainty instead of fabricating a version.

A hash chain inside one database is not a WORM archive. A privileged administrator could rewrite both events and the head. The supplied PostgreSQL role script removes update/delete privileges on audit events from the application identity. Production should export signed/trusted heads and events to independently controlled immutable storage according to policy.

Raw business evidence is stored in access-controlled SQL rows, not copied indiscriminately to telemetry. Enable encryption at rest, encrypted backups, approved retention and restricted evidence access. TLS protects transport; it does not encrypt stored columns. The reference does not claim application-level field encryption or legal certification.

## 12. Observability and business outcomes

The code carries W3C context through the transactional outbox, uses Temporal tracing interceptors backed by OpenTelemetry, and restores context across the bounded model executor. The HTTP integration test verifies that the model audit's trace ID matches the originating outbox context. MCP forwards trace headers through its transport context.

| Signal | Use | Cardinality / privacy rule |
|---|---|---|
| API admission latency and errors | Detect API/database pressure. | Route templates and status, not raw URLs/questions. |
| Model/tool duration and failures | Identify dependency degradation. | Fixed domain/tool names. |
| Tokens and planning cost | Capacity and budget trends. | Aggregate by approved model/domain dimensions. |
| Outbox retry/dead-letter counters | Detect delivery failure. | Result label is bounded. |
| Retrieval cache hits/misses | Identify stale/version churn or poor reuse. | No query text in metric labels. |
| Audit events and business feedback | Explain decisions and measure accepted outcomes. | Authenticated, tenant-scoped evidence access. |

A successful HTTP response, a completed model call and a successful business action are different events. Dashboards should show completion, human rejection/revision/override and downstream failure separately. Model output that a reviewer rejects must not count as a successful business result.

The supplied alert thresholds are starting hypotheses. Enable the required histogram buckets, validate exported metric names on your selected runtime, and calibrate thresholds from load tests. The optional local collector stack is for inspection, not a production telemetry architecture.

## 13. Context, RAG and caching

`KnowledgeStore` ingests immutable document versions, chunks text with overlap, filters by tenant/scope/version, ranks matches and caches bounded results. Cache keys include every access-relevant dimension. Ingestion invalidates the local cache. Source versions make stale-document reuse explicit.

The retrieval engine is a small-corpus lexical baseline with a 1,000-chunk candidate limit. It demonstrates the ingestion/access/version/citation boundary and is not presented as a scalable semantic search engine. Replace its ranking/storage adapter with an indexed full-text/vector/hybrid implementation and evaluate retrieval recall for a larger corpus.

Live payment state is read through tools, not stored in a general answer cache. Mutation results are protected by idempotency, not an opportunistic cache. Never cache an authorization decision past its resource/policy validity window.

`ConversationStore` is tenant-scoped and uses optimistic sequence checks. Committing a completed run to a session verifies the original question. The context view keeps complete assistant tool-call/result groups; it does not orphan a tool response or fabricate a summary. Original audit evidence remains outside the bounded context view.

Window compaction can lose earlier facts. Multi-turn evaluations must measure that loss. For domains requiring durable facts across long sessions, add a reviewed fact-summary schema with provenance and uncertainty, rather than trusting arbitrary prose summaries. The current implementation uses pinned source evidence and recent complete turns.

## 14. Multi-agent coverage and failure containment

The review manifest identifies every section, source version and specialist. Workers have isolated contexts and read-only review tools. The writer receives worker findings as evidence and no tools. The orchestrator batches children to bound concurrency and shared spending.

Coverage requires all expected identities, the correct source version, successful completion and the section's own evidence citation. Unexpected and duplicate results are defects. Fifty returned messages do not prove fifty reviewed sections. A timeout plus a blank scanned page must remain visible; fluent synthesis cannot convert them into complete work.

PDF extraction rejects encrypted/oversized documents and pages with no extractable text. A scanned page returns `OCR_REQUIRED_PAGE_n`; there is no silent OCR success. An isolated OCR adapter is an explicit extension, and the caller must resubmit a traceable reviewed extraction. Document parsing should run in a constrained service for hostile large-scale uploads; JVM byte/page limits are not a substitute for OS isolation.

## 15. Evaluation and model-change governance

Use the cheapest reliable grader:

| Grader | Appropriate checks | Limit |
|---|---|---|
| Code | Schema, permitted actions, source IDs, coverage, version equality, expected/forbidden facts. | Does not prove semantic correctness. |
| Model judge | Supported conclusions, material omissions, relevance and report quality. | Requires calibration; can share the generator's biases. |
| Human | Ambiguous cases, business risk and calibration labels. | Cost, disagreement and reviewer consistency must be managed. |

Runtime report grading is separate from offline release evaluation. The former decides whether this report should be revised. The latter decides whether a model, prompt, context or routing change can ship.

`EvaluationRunner` requires per-segment pass rates to meet the threshold. Its 250-case synthetic regression test deliberately passes the overall average while two segments fail, blocking release. The value 0.85 is an example gate from the requirements, not a universal quality standard.

Conversation cases include a conversation ID, turn number, expected evidence, required facts and forbidden claims. Tests cover invented prior outcomes and topic contamination. The included fairness pair verifies grader invariance to irrelevant supplier names; it does not establish that a live model is fair. Inspect corpus, prompts, examples and routing with representative reviewed pairs and segment-level results.

Reviewer feedback is stored durably. Curate it before adding it to a golden dataset; do not automatically deploy prompt changes or treat every override as truth. Keep training/tuning, calibration and final test sets separate.

## 16. SLOs, availability and disaster recovery

The following are candidate targets to validate, not measurements claimed by this repository:

| Objective | Candidate target | Measurement boundary |
|---|---|---|
| API availability | 99.9% monthly | Authenticated valid admission/read requests, with documented dependency exclusions. |
| Admission latency | p95 below 500 ms | HTTP acceptance, excluding model work. |
| Automated investigation | p95 below 60 seconds | Queue + model + tools; exclude human waiting separately. |
| Accepted report coverage | 100% required units | Identity/version/success checks, not message counts. |
| Duplicate business action | Zero | Authoritative business service reconciliation. |
| Recovery objective | RTO 30 minutes, RPO 5 minutes as initial hypotheses. | Joint recovery of application state, Temporal state and downstream effects. |

Multiple stateless API/worker replicas do not make the database or Temporal service highly available. The Compose Temporal development server uses local SQLite persistence and is deliberately unsuitable as a production HA deployment.

Use an HA PostgreSQL service with point-in-time recovery and a supported Temporal deployment. Rehearse restoring both stores to compatible points. Reconcile business operations against the authoritative payment system before reopening mutation traffic. Restore idempotency records for at least the full retry/replay horizon.

A database backup is not a recovery test. Record the actual restore duration, missing/duplicate work, restored audit-head consistency and downstream reconciliation results.

## 17. Deployment, upgrade and rollback

Use separate migration and runtime database identities. The production profile disables automatic Flyway migration. `DatabaseMigration` can run as a pre-deployment job using migration-only credentials. Apply the runtime-role restrictions afterwards.

Kubernetes examples provide non-root execution, read-only root filesystem, resource limits, probes, a disruption budget and a bounded HPA. Environment-specific secrets, image digests, network allow rules, TLS ingress and backend endpoints must be supplied. The default-deny network policy alone deliberately blocks traffic until explicit allow rules exist.

Temporal workflow history is part of the compatibility contract. Do not reorder commands in an existing workflow implementation and assume replay will work. Use workflow versioning/patching or keep old worker builds available until their executions finish. Replay captured histories before rollout. The included replay test verifies the current implementation against its generated history; it is not a substitute for historical production histories.

Database changes should be expand/migrate/contract. A code rollback must remain compatible with the new schema and in-flight workflow histories. Never attempt to roll back a completed external refund by simply restoring an old application database.

## 18. What to verify before a real release

| Gate | Required evidence |
|---|---|
| Functional/NFR tests | Passing default suite, real PostgreSQL suite and domain integration tests. |
| Model quality | Frozen representative datasets, calibrated rubric, per-segment and multi-turn results. |
| Security | OIDC/mTLS tests, case-level permissions where required, dependency/image scans and adversarial tool/document cases. |
| Performance | Admission and completion percentiles, queue delay, database saturation, provider quota behavior and cost under load. |
| Recovery | Worker/DB/network failure drills, outbox redrive, stale approval handling and restore/reconciliation exercise. |
| Governance | Approved prompts/policies, retention, evidence access, operational owners and release/rollback sign-off. |

The implementation intentionally makes these boundaries visible so a team can test them, change them and document the resulting trade-offs.

## Primary references

- Spring AI tool lifecycle and low-level model tool calling: https://docs.spring.io/spring-ai/reference/api/tools.html
- Spring AI observability: https://docs.spring.io/spring-ai/reference/observability/index.html
- Spring AI evaluation: https://docs.spring.io/spring-ai/reference/api/testing.html
- Spring AI MCP server/client documentation: https://docs.spring.io/spring-ai/reference/api/mcp/mcp-stateless-server-boot-starter-docs.html and https://docs.spring.io/spring-ai/reference/api/mcp/mcp-client-boot-starter-docs.html
- Temporal Java workflow determinism: https://docs.temporal.io/develop/java/workflows/basics
- Temporal Activity idempotency: https://docs.temporal.io/activity-definition
- Temporal Java test service and replay: https://docs.temporal.io/develop/java/best-practices/testing-suite
