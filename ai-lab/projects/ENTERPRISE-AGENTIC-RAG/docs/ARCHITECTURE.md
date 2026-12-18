# Architecture and design decisions

![Reference architecture; see implementation status for delivered coverage](ENTERPRISE-AGENTIC-RAG-ARCHITECTURE.png)

## Component responsibilities

| Boundary | Input → output | Why it exists |
|---|---|---|
| Source admission | Authenticated approved source + readers → ingestion job | Content cannot select its own tenant, executable tools or credentials. The operator explicitly approves activation. |
| Extraction | Original bytes → canonical typed blocks + locators | Preserve paragraphs, headings, code and table relationships before embedding. |
| Index publication | Staged version + complete vectors → active version pointer | Incomplete ingestion must not replace the last usable version. |
| Retrieval | Authorized task and query variants → ranked children → evidence bundle | Security/metadata filtering happens before rank limits in each lane. |
| Workflow | Persisted run → one bounded action → next checkpoint | Crash recovery does not depend on a Java thread or chat history. |
| Model boundary | Versioned prompt + explicit data → strict JSON | Planner, generator and judge are roles with different output contracts; no automatic model tools. |
| Verification | Immutable candidate + evidence → code and semantic assessments | Correct format does not prove correct meaning; semantic approval does not bypass access control. |
| Release | Passing bindings + current authority + required approval → answer/outbox | The exact evaluated candidate is released atomically once. |

## Pattern decision

| Situation | Implemented choice | Trade-off |
|---|---|---|
| Known high-level task lifecycle | Explicit durable workflow | Predictable recovery and audit; adding states requires schema/compatibility discipline. |
| Uncertain missing evidence | Bounded corrective agent | Model may suggest query repair; code retains scope, versions, entities and limits. |
| First draft needs revision | Evaluator–optimizer | A revision consumes the same root budget and receives full validation. |
| Independent retrieval methods | Fan-out/fan-in | Dense, BM25 and exact lanes overlap; RRF and deduplication reconcile them. |
| Long human delay | Persisted review task | Worker threads and model resources are released while waiting. |
| Unsupported answer | Abstention/input request | Availability of an answer is subordinate to evidence and authorization. |
| Multiple model responsibilities | Role separation within one runtime | Multiple roles are not automatically autonomous multi-agent systems. No gratuitous network delegation. |
| External agent/tool interoperability | Deferred | MCP/A2A were requirements of the separate payments project; they are not needed for this local knowledge baseline. |

## Ingestion and provenance

`Ingestion` creates a canonical job, then executes actual Spring Batch parse, index and activate steps with a JDBC job repository. External parsing/embedding occurs outside database transactions. The document version is immutable: reusing a version label with different bytes fails. Content hashes, parser identity, embedding contract and chunker version participate in index identity.

Markdown uses the CommonMark AST with source line ranges. Live PDF/DOCX parsing uses the local Docling adapter. The demo's simple POI/PDFBox/Tika path is explicitly marked as requiring source/layout review; it does not claim OCR or complex table validation. Document-level ACL is the supported security partition. Restricted sections must be separate source documents.

Parent and child chunks retain source block identifiers and locators. Defaults are 600 child tokens and 1,500 parent tokens. Large tables are divided by row with repeated headers; a single oversized row, paragraph, list or code block is quarantined. Paragraphs are intentionally not split into isolated sentences that could detach an exception from its rule. Advanced semantic/LLM chunking is a future experiment, not silently substituted.

## Hybrid retrieval

1. Validate service, document/version constraints and exact entities; retain the original query during rewrites.
2. Embed each permitted query; run dense, BM25 and exact-entity lanes concurrently.
3. Apply tenant, principal ACL, effective/activation time, version and embedding-contract filters inside each lane before its limit.
4. RRF combines the best rank per modality across variants, so repeating a query does not amplify votes. Exact hits receive a small protected candidate quota.
5. A local cross-encoder reranks at most 40 candidates. Select up to eight children, expand at most four distinct parents, and retain at most 6,000 context tokens under both generation and judge tokenizers.
6. Recheck the evidence before every model operation and release. All citations refer to preserved source spans and source/text hashes.

Exact pgvector search is the initial default (`copilot.ann=false`). HNSW is optional and must be compared with the exact authorized baseline. Restrictive ACL filters can reduce ANN recall. The schema has an HNSW index and the opt-in path enables iterative scan; measure actual plans and filtered recall before enabling it.

The H2 mode uses a deterministic hash embedding and a Java BM25 reference formula. It tests application wiring and access behavior. It does not validate PostgreSQL query plans, HNSW, DMR semantics or real cross-encoder quality.

## Corrective workflow

![Corrective workflow](ENTERPRISE-CORRECTIVE-AGENT-FLOW.png)

| State group | Decision |
|---|---|
| Planning and plan validation | Immutable requirements, permitted tools, acyclic dependencies and bounded query variants |
| Evidence validation and grading | Sufficient → generate; insufficient → query rewrite; conflict → abstain; unknown → request input |
| Candidate validation | Hard citation/policy failure → fail; repairable shape/coverage issue → answer rewrite |
| Semantic grading | Pass → review/release; revise → answer optimizer; retrieve → evidence repair; unresolved review/insufficiency → abstain |
| Review | Approve exact binding; edit creates a new candidate needing fresh validation and approval; reject/request evidence remain explicit |
| Terminal | Completed, partial, abstained, rejected, cancelled, failed or expired; late workers cannot publish |

The three templates intentionally constrain the problem space. The planner is model-assisted for comparisons; Q&A and briefs begin with deterministic requirement templates. Search and version comparison are planner-visible operations. Entity lookup and section expansion are controlled internal retrieval operations, not arbitrary model SQL.

## Durable execution without Temporal

`Runs` serializes checkpoint updates with database row locks. Workers acquire a 90-second lease and increasing fence. Every subsequent mutation checks the fence, state, owner and deadlines. Cancellation increments the fence. Recovery redispatches a bounded state after the lease expires; it may repeat a read-only model or retrieval request, but all attempts consume durable budgets. This is at-least-once action execution with a single atomic release, not exactly-once inference.

Human waits are stored as state with expiry. Model attempts reserve call/token budgets before dispatch. A crash after dispatch but before usage reconciliation retains the reservation. Provider usage above the reservation fails rather than silently overspending. No network call is enclosed in a long database transaction.

The output record and outbox entry are committed together under a unique run constraint. A downstream dispatcher is not included; if added, it must use idempotent consumers, delivery status and a DLQ. The current application does not execute operational actions.

## Deliberate conservative choices

Any source activation or ACL update increments the tenant epoch, invalidating older evidence/reviews/reads. This is safe but coarse: changing an unrelated document can require a new run. Per-document epochs would reduce invalidation at the cost of more complex race handling.

The semantic `REVIEW` outcome currently abstains. Humans cannot override invalid citations or missing support. Broader adjudication workflows, automatic source change feeds, cross-tenant shared caches, distributed quotas and MCP/A2A federation require additional design and tests.
