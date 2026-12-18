# Requirements, implementation and acceptance evidence

Paths below are relative to the repository. Core classes are in `platform-core/src/main/java/com/example/nfr/core/`; payment/review classes are in the corresponding application's Java package. Tests are in core or evaluation `src/test/java`. “Implemented” identifies an executable baseline, not certification for your deployment.

| Requested capability | Implementation | Evidence / remaining boundary |
|---|---|---|
| Minimum business projects | payment-app and review-app, shared core, policy-mcp, evaluation | Two business services; no code-review application |
| Augmented LLM | AnswerApi, zero-tool single-turn policy answer | PaymentHttpTest verifies one model response |
| Known workflow / chaining | Proposal → human gate → revalidation → action | PaymentHttpTest, DurableWorkflowTest |
| Routing | PaymentRouter trusted request type; DocumentPipeline specialist routing | STATUS/POLICY route test; section routing test |
| Unknown trajectory / agent | AgentWorkflowImpl native model/tool loop | NativeModelAdapterTest and actual workflow tests |
| Fan-out / parallel tools | Async tool Activities, payment fixture requests independent evidence together | Payment HTTP flow; live model decides its actual tool requests |
| Orchestrator–workers | ReviewWorkflowImpl, four concurrent children per batch | ReviewHttpTest runs three real child workflows |
| Least-privilege workers | Domain tools, review-only identities, no tools for report/judge/answer | ContextAndGuardTest, ToolCatalog |
| Completeness before synthesis | CoverageGuard checks exact IDs, versions, status and section evidence | 50/48, duplicate-count masking and stale-result tests |
| Evaluator–optimizer | Draft → grade → defects → at most three drafts | Executable ReviewActivities/Workflow; live semantic quality unmeasured |
| Code/model/human grading | EvaluationRunner, optional model judge, feedback API | Synthetic gate and code tests; judge calibration/human dataset required |
| Per-segment scores | Every segment must reach 0.85 | Synthetic 250-case demonstration rejects despite 0.888 average |
| Multi-turn | ConversationStore/API and ContextWindow | CAS, transcript commit, invented question, pairing and synthetic continuity tests |
| Guardrails | JWT/scope/resource binding, evidence/action schemas, budget and no-progress checks | Core controls and HTTP denial tests |
| Java hooks | LifecycleHooks before/after model/tool and on failure | Audit/observations emitted; application-owned extension points |
| Tools / business APIs | Spring AI callbacks; PaymentLedger simulator; REST APIs | Real HTTP tests; real payment connector remains an explicit integration task |
| MCP | PolicyMcpClient and stateless authenticated policy-mcp server | Real SDK-to-HTTP-server integration test |
| Failures/retries/timeouts | Temporal retry policy, executor deadline, circuit breaker, outbox retry | FailureControlsTest, DurableWorkflowTest; infrastructure chaos still required |
| Cache | Scoped/versioned retrieval cache; completed model-step persistence | Cache isolation and acknowledgement-gap reuse tests |
| HITL | Independent reviewer, proposal hash, timer, code revalidation | HTTP approval, replay, expiry and separation tests |
| Cost/token/step budgets | SQL reservation ledger, shared child budget, turn/tool/time ceilings | Concurrent reservation and exhausted-budget tests; price configuration illustrative |
| Admission/backpressure | DB tenant limit/rate, bounded HTTP/JDBC/model/worker resources | Tenant/rate tests; production load measurement outstanding |
| Observability/tracing | Micrometer, OTel, W3C outbox and Temporal bridge | HTTP→outbox→model trace assertion; collector deployment untested |
| Audit | Transactional sequenced hash chain and action records | Tamper/tail/rollback tests; not immutable administrator-proof storage |
| Outcomes | ACCEPT / NEEDS_REVISION / OVERRIDE + downstream result | HTTP feedback test; analytics/export-to-eval process documented |
| Stable/live/persistent data | KnowledgeStore / read tools / SQL+Temporal+sessions | Distinct access paths; live financial source is simulated |
| RAG | Immutable chunks, scoped lexical index/search, retrieved context | Isolation/version tests; semantic vector retrieval not implemented |
| Progressive context | Tool evidence loaded when requested; isolated worker section | Native loop and child workflow tests |
| Compaction | Drop whole oldest message groups within bounded context | Pair integrity test; no semantic-summary memory system |
| Prompt assets/versioning | Embedded system contracts plus RunInput version IDs | Source/version governed; no external prompt registry |
| Model selection/up/down | Provider seam and evaluation protocol | No automatic model-tier router or measured downgrade claim |
| Fairness/transparency | Paired synthetic grading test; four-point review protocol | Live fairness audit and representative corpus still required |
| Document extraction | Bounded text/PDF extraction and unit manifests | Text routing test; OCR explicitly rejected, not implemented |
| HA/DR/deploy/rollback | Production guard, Docker/K8s examples, CI, migration main, runbook | TLS, HA, backup restore and container deployment not exercised here |

## Decision reconstruction

The run ID is the decision ID. `request_payload` retains user input, identity, prompt/policy versions and pinned evidence; model_results/audit record model, usage, latency, stop reason, output and tools; proposal/approval/action records identify authorization and effects; outcomes retain human feedback. Conversation storage identifies session/turn relationships. API route responses explain the selected pattern; specialist routing is retained in the review manifest.

Not every requested field is a standalone column: join the run, audit, model and session records. There is no calibrated confidence score, and provider model identifiers may not expose an immutable backend revision. Retrieval cache statistics are aggregate; there is no per-answer cache-hit field. Routing reasons in current API responses are not a separate persisted decision-event schema. If your audit policy requires these fields in one immutable decision envelope, extend the schema and validate its completeness before production. Do not fabricate confidence or backend model versions to fill missing fields.

## Deployment work that remains intentionally explicit

Real payments integration, OCR, enterprise case-level permissions, semantic/vector retrieval at scale, automatic model-tier routing, calibrated confidence, WORM evidence export, production retention jobs, provider-global quota control and infrastructure recovery certification are not silently claimed as implemented. They are documented extension/acceptance boundaries. The supplied runtime and tests make the core execution contracts concrete so these integrations can be added without hiding their NFR obligations.
