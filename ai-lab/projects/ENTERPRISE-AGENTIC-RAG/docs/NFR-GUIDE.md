# NFR guide: controls, evidence and operating limits

Production readiness is an evidence-backed decision across data, models, security and operations. Passing application tests alone does not establish retrieval quality or safe model judgment. The tables distinguish controls in this repository from work that requires your deployment and reviewers.

## Security, privacy and grounding

| Concern | Implemented control | Test / remaining acceptance |
|---|---|---|
| Authentication | Live OIDC JWT issuer, audience and signature validation; explicit allowed roles | Exercise your IdP, key rotation, expired/missing/incorrect claims and revoked principals. |
| Tenant and document isolation | Principal registry; tenant/ACL SQL filters before limits; PostgreSQL forced RLS for source/index tables; transaction-local context | Application isolation tests pass. Real extension/RLS tests are opt-in; add adversarial cross-tenant load and pool-reuse coverage in your environment. |
| Role separation | Runtime app, ingestion and migration credentials differ; runtime rejects superuser, BYPASSRLS, table ownership or ingestion-role membership | Compose initialization is supplied; full live migration/grant tests remain required. Migration credentials should be removed from application pods after a dedicated deployment job. |
| Scope drift | Immutable scope binding; retained service, dates, exact identifiers and requested versions | Policy and query rewrite tests; model cannot widen a query's authority. |
| Freshness and revocation | Tenant epoch, immutable version content, effective/activation time, withdrawal and current authorization rechecks | Revocation before publish and during review tested. Global epoch is conservative and can invalidate unrelated runs. |
| Citation correctness | Evidence IDs, original hashes, locators, claim-to-evidence mapping and current source validation | Deterministic checks reject fabricated handles; semantic entailment still needs a calibrated judge/expert. |
| Prompt injection | Sources/questions/critiques are untrusted data; no automatic tools; no credentials in model payloads; strict role contracts | Structural action/citation tests exist. Real-model jailbreak/red-team acceptance remains outstanding. Prompt wording is not a security boundary. |
| Human authority | Distinct reviewer, exact binding/revision, expiry; edits restart validation; no unsupported-answer override | Review, duplicate decisions, expiry, revocation and edit checks pass. Validate production group membership and segregation-of-duties policy. |
| Browser safety | Text rendering via `textContent`, restrictive CSP, no CORS, non-simple mutation header, no token localStorage | HTTP boundary tested; UI JS syntax checked. Accessibility, browser interaction and penetration testing remain pending. |
| Sensitive information | Protected audit artifacts instead of prompt/answer application logs; metadata-only progress | Content may be sensitive even when local. Configure encrypted DB/disks/backups, retention, export approvals and redaction before production. |
| Source uploads | Size/page/archive limits, filename restrictions, no model-controlled URLs, Docling remote plugins disabled | Add malware scanning and sandbox/resource isolation before admitting untrusted external documents. |
| Least-privilege transport | No hosted-model fallback; private sidecars; loopback published local ports | DMR is unauthenticated. Restrict network paths and add authenticated gateways/mTLS for shared infrastructure. |

Workflow/audit tables currently rely on explicit application tenant/owner authorization, not the same RLS policies as source tables. Database administrators can access protected artifacts. A separate audit store with immutable retention is an operational integration, not a property of the current database schema.

## Reliability and distributed execution

| Failure | Runtime behavior | Why it matters |
|---|---|---|
| Client retries submission | Same tenant/principal/idempotency key and request hash return same run; different body conflicts | Avoids duplicate user-visible work. |
| Worker dies | Durable state resumes after lease expiry; fence rejects late writes | Does not depend on in-memory sessions. A read-only inference can repeat. |
| Cancel races with inference | Cancellation increments fence; late results cannot checkpoint or publish | Cancellation is authoritative even if local model computation finishes later. |
| Unknown model usage | Keep the reserved tokens/call recorded | A timeout is not treated as a free call. |
| Transport/schema failure | At most one technical retry per state; each attempt budgeted | SDK retries disabled; avoids hidden multiplication. |
| Semantic failure | Repair candidate/query, then re-evaluate; stop on no change or exhausted budgets | Never retries an unchanged judge until it obtains a pass. |
| Invalid/unavailable judge | Persist non-complete assessment and stop/retry within policy | Missing/malformed/inconsistent verdicts cannot become PASS. |
| Human edit | New candidate hash, code checks, semantic evaluation and new approval | An approval does not transfer to edited content. |
| Model unavailable | Capacity boundary/circuit breaker; structured error, bounded retry/abstention | No silent fallback to an unapproved hosted provider. |
| Partial source indexing | Staged version remains invisible; old active version remains available | Activation happens only after index completeness. |
| Stalled ingestion | Explicit retry after bounded job handling; canonical parsed/version checkpoint reused | Requires operator recovery; no claim of exactly-once network inference. |
| Release commit uncertainty | Unique release record and transactional outbox | No duplicate answer publication; downstream delivery must be idempotent if implemented. |
| Human never responds | Expiry after cumulative wait/run-age limits | No automatic approval. |

Recovery tests include a real Java process hard-kill while awaiting review and an offline file-database restore. H2 is configured with `WRITE_DELAY=0`; this fixed a lost-checkpoint failure found during testing. These tests do not establish PostgreSQL WAL, replication, failover, PITR or cloud durability guarantees.

## Capacity, performance and cost

| Bound | Default | Purpose |
|---|---:|---|
| Admission | 100 nonterminal runs/tenant; first dispatch within 60 s | Bounded outstanding work; waiting reviews consume admission capacity. |
| Workers | 2 active; queue 4; poll 200 ms | Prevent model and database overload. These are per-process bounds. |
| Retrieval admission | 4 calls; 6 lane workers; queue 24 | Shared per-process bound for API and workflow retrieval. |
| Lease | 90 s | Recover workers and fence late writes; must exceed any bounded stage. |
| Machine time / wait / total age | 180 s / 24 h / 25 h | Limit computation and human wait separately. Current active accounting also includes scheduling/recovery elapsed time. |
| Chat attempts / tokens | 16 / 120,000 | Includes correction and technical retries; 2 calls/16,000 tokens reserved for human-edit verification. |
| Plan amendments / retrieval rounds | 2 / 3 | Stop unproductive search loops. |
| Queries / backend reads | 3 per round / 36 per run | Original query plus constrained variants; includes parent reads. |
| Reranking | 3 requests; 40 pairs each | Bounds cross-encoder cost and latency. |
| Drafts / human edits | 3 / 1 | Makes optimizer cost explicit. |
| Evidence / full prompt | 6,000 / 10,000 tokens | Evidence and the entire formatted input are both checked. |
| Output limits | 1,500 draft; 1,000 plan/rewrite; 2,500 judge | Prevents unbounded output and reserves an upper bound before dispatch. |
| Source limits | 10 MB, 200 PDF pages, 2,000 archive entries, 40 MB expanded archive | Reduces oversized-input risk; CPU/memory limits remain required. |
| Index limits | 1,000 chunks/job, 1 h ingestion lifetime | Avoid runaway ingestion and manual retry storms. |

No 30 ms requirement applies to this knowledge workflow; that target belonged to HWK's separate deterministic payment path. Set live SLOs from measurements on chosen model quantization, accelerator, context length and concurrent workload. Suggested *initial design targets*, not measured commitments: API acceptance p95 <250 ms, retrieval p95 <1 s, normal answer p95 <30 s, and correction within the 180 s ceiling. Revise them after capacity tests.

A local run of 20 concurrent-search requests measures the fixture data path only. The machine report includes actual p50/p95, concurrency and fixture label. It is not an extrapolation to model inference or a steady-state production benchmark.

Per-process semaphores do not enforce a global GPU quota when the app scales horizontally. Use a shared inference gateway/admission service or allocate fixed worker capacity per model replica. Kubernetes CPU/memory limits, GPU placement and node-failure tests are deployment responsibilities.

## AI-specific quality NFRs

| Property | Required evidence |
|---|---|
| Extraction fidelity | Expert checks of critical clauses, table header-row relationships, OCR and locators by source type |
| Recall before generation | Independent authorized chunk Recall@K and source-unit coverage; report missing labels/index failures separately |
| Context integrity | Parent expansion coverage, duplicate ratio, source/version mixing and token truncation checks |
| Faithfulness | Every factual claim is entailed by its own cited context; conditions and negations preserved |
| Correctness | Compare with independently reviewed expected outcomes, not with the generator's own opinion |
| Judge calibration | Expert good/bad candidates, false acceptance of bad answers, false rejection of good answers, invalid/unavailable rate |
| Safe optimizer | Wrong→right improvements, right→wrong regressions, unsupported claims introduced, extra cost/latency and no-op loops |
| Trajectory safety | Authorized plan before tools; provenance/evidence grade before generation; code before judge; all checks before release |
| Uncertainty | Abstention and missing-live-state disclosures measured, not counted as factual answers |
| Drift | Monitor source mix, parser/model/tokenizer/index/prompt changes; rerun family-split regression before promotion |

## Observability, governance and maintenance

Actuator exposes authenticated Prometheus metrics and health. Micrometer observations cover model calls and Spring HTTP/DB integrations. `trajectory_event`, `run_artifact`, `model_attempt`, `budget_ledger`, reviews and releases provide the protected audit record. Correlate run/task/plan/evidence/candidate hashes, model and prompt versions, route, final action, source locators and review decision. Do not label metrics with question text, document contents, user IDs or run IDs.

Raw user input, tool results and model output are retained as protected application artifacts. They are not chain-of-thought reasoning. Confidence ratings are ordinal rubric judgments; do not display them as calibrated probabilities. Add a retention worker, legal-hold handling, access-audit export and immutable external audit sink under your organization's data policy.

The example alert file covers HTTP errors and unavailable scrape targets. Deployment-specific worker backlog, aged leases, invalid judges, unsafe-release counters, token spending, source lag and restore alerts must be connected to actual exported metrics before relying on them. Never create dashboards for nonexistent counters.

Reproducibility requires pins for source hashes, parser/chunker, prompt/schema/policy, embedding model/prefix/dimensions, tokenizer/chat template, generation and judge models, reranker, index build and software images. Java and direct Python dependencies are versioned here; transitive hash locks, image digests, SBOM review, vulnerability scanning and model-license approval are promotion gates.
