# Enterprise Agentic RAG — unified implementation blueprint

**Application:** Enterprise Knowledge Copilot  
**Revision:** 2.0 · 27 October 2026  
**Status:** Complete implementation specification; integrated application acceptance pending.  
**Profile:** `corrective-verified-v1`  
**Scope:** Local RAG + planned corrective agent + evaluator–optimizer + independent evaluation + production NFRs.

This document replaces the two predecessor plans as the implementation reference. It includes the complete foundation and corrective extension.

## Contents

- [1. One application and one authoritative specification](#1-one-application-and-one-authoritative-specification)
- [2. Business use cases and worked correction](#2-business-use-cases-and-worked-correction)
- [3. Architecture, runtime boundaries and hot-path placement](#3-architecture-runtime-boundaries-and-hot-path-placement)
- [4. Technology and compatibility decisions](#4-technology-and-compatibility-decisions)
- [5. Ingestion, extraction and publication](#5-ingestion-extraction-and-publication)
- [6. Structure-aware hierarchical chunking](#6-structure-aware-hierarchical-chunking)
- [7. Canonical schema and metadata](#7-canonical-schema-and-metadata)
- [8. Authorization, freshness and index consistency](#8-authorization-freshness-and-index-consistency)
- [9. Local model deployment and isolated clients](#9-local-model-deployment-and-isolated-clients)
- [10. Hybrid retrieval and reranking](#10-hybrid-retrieval-and-reranking)
- [11. Context construction and citations](#11-context-construction-and-citations)
- [12. Roles, allowlisted tools and deterministic hooks](#12-roles-allowlisted-tools-and-deterministic-hooks)
- [13. Planning and bounded replanning](#13-planning-and-bounded-replanning)
- [14. Evidence grading and corrective retrieval](#14-evidence-grading-and-corrective-retrieval)
- [15. Generation and answer evaluation](#15-generation-and-answer-evaluation)
- [16. Spring AI evaluators and integration](#16-spring-ai-evaluators-and-integration)
- [17. Rubrics, scores and assessment bindings](#17-rubrics-scores-and-assessment-bindings)
- [18. Prompt contracts and feedback isolation](#18-prompt-contracts-and-feedback-isolation)
- [19. Corrective control algorithm and stopping rules](#19-corrective-control-algorithm-and-stopping-rules)
- [20. Unified budgets and application configuration](#20-unified-budgets-and-application-configuration)
- [21. Human review and approval integrity](#21-human-review-and-approval-integrity)
- [22. Durable lifecycle and data model](#22-durable-lifecycle-and-data-model)
- [23. Offline evaluation versus production refinement](#23-offline-evaluation-versus-production-refinement)
- [24. Golden datasets and expert annotation](#24-golden-datasets-and-expert-annotation)
- [25. Separate quality stages and metrics](#25-separate-quality-stages-and-metrics)
- [26. Calibrate the judges independently](#26-calibrate-the-judges-independently)
- [27. Component and real-service testing](#27-component-and-real-service-testing)
- [28. Trajectory and multi-turn testing](#28-trajectory-and-multi-turn-testing)
- [29. Production NFRs](#29-production-nfrs)
- [30. Failure routing and degradation](#30-failure-routing-and-degradation)
- [31. Observability and audit](#31-observability-and-audit)
- [32. Performance, quality gates and controlled experiments](#32-performance-quality-gates-and-controlled-experiments)
- [33. Repository, ports, APIs and user experience](#33-repository-ports-apis-and-user-experience)
- [34. Integrated milestones and acceptance](#34-integrated-milestones-and-acceptance)
- [35. Pattern decisions and optional scope](#35-pattern-decisions-and-optional-scope)
- [36. Implementation handoff, coverage and current status](#36-implementation-handoff-coverage-and-current-status)
- [37. Primary references and source provenance](#37-primary-references-and-source-provenance)

## 1. One application and one authoritative specification

Build the **Enterprise Knowledge Copilot**: one Java-first local RAG application with a planned corrective agent, evaluator–optimizer, independent evaluation, durable workflow and human review. This document includes the complete foundation and correction design. Neither predecessor is required to implement the scope.

This revision supersedes `LOCAL-AGENTIC-RAG-BLUEPRINT.md` and `EVALUATOR-OPTIMIZER-IMPLEMENTATION-PLAN.md` as implementation instructions. Preserve those originals as historical inputs. Their conflicting budgets, workflow states, endpoint names and milestone numbering are replaced by the unified contracts below.

**Core flow:** plan → retrieve → grade evidence → correct retrieval if needed → generate → deterministic validation → grade answer → revise answer or retrieve missing evidence → recheck → release, clarify, review or stop.

| Area | Canonical decision |
|---|---|
| Application | One Spring Boot repository and executable artifact with API, worker and offline evaluation roles |
| Sources | Local PDF, DOCX and Markdown; approved policies, procedures, architecture and runbooks |
| Retrieval | Structured extraction, parent/child chunks, pgvector, actual BM25, exact lookup, RRF, reranking, ACLs and citations |
| Business tasks | Procedure Q&A; document/version comparison; reviewed operational brief |
| Corrective behavior | Explicit planning, evidence grading, query rewrite/replanning, answer grading and answer rewriting |
| Release authority | Java policy plus required human review; models return proposals and assessments |
| Local inference | DMR for compatible chat/embedding artifacts; separate local reranker; isolated generator/judge clients |
| Workflow | Spring Batch ingestion and PostgreSQL-backed Java state machine; no Temporal required |
| Protocols | MCP optional for an actual external consumer; A2A/remote multi-agent topology outside baseline |
| Business permissions | Read evidence and draft knowledge outputs; no payment authorization or runbook execution |
| Delivery status | Implementation specification, not a completed application or measured production certification |

RAG is the selected application foundation. Evaluator–optimizer does not intrinsically require RAG: structured facts, database results or REST responses could implement the same `EvidenceService` contract later. Those connectors are optional extensions, not hidden prerequisites.

“Corrective agent” describes this bounded design, inspired by corrective retrieval and evaluator–optimizer patterns. It is not a claim to reproduce the CRAG research implementation or benchmarks. Unrestricted web search is not part of this local workflow [S22].

### Merge resolutions

| Previous ambiguity | Final resolution |
|---|---|
| Foundation assumed to exist in second plan | Included and must be built |
| One versus two answer repairs | Three machine-created candidates maximum: initial plus two revisions |
| Two versus three retrieval rounds | Three rounds maximum: initial plus two evidence corrections |
| Planning implicit | Typed plan, requirement map, allowed actions, validation and versioned amendments |
| “Rewrite” ambiguous | Query rewrite and answer rewrite are distinct actions/prompts/counters |
| Runtime `agent_run` versus `evaluation_run` | `workflow_run` for production; `experiment_run` for offline batches |
| Different model/token limits | One `corrective-verified-v1` configuration, including explicit planning/evidence-grade cost |
| Runtime score mistaken for accuracy | Runtime rubric findings separated from expert-labelled offline metrics |
| Two sets of APIs/milestones | Unified `/runs` lifecycle and integrated M0–M8 delivery plan |

## 2. Business use cases and worked correction

All examples below are synthetic operational policies for testing. They are not statements about a bank's actual controls.

| ID | Use case and request | Sources | Main defect classes | Release policy |
|---|---|---|---|---|
| UC1 | Procedure Q&A: “Can Operations restart ACH Intake now, and what prerequisites apply?” | Restart runbook, approval procedure, settlement-window restrictions | Missing exception, invented current state, wrong approver, unsupported command | A source-backed conditional answer may auto-release after checks; live operational action is out of scope |
| UC2 | Version comparison: “What changed between v3 and v4, and which teams are affected?” | Both procedure versions, ownership map, linked architecture document | Same-version comparison, reversed before/after, missing material change, fabricated impact | Low-risk factual diff may auto-release; unresolved conflict or material ambiguous impact goes to review |
| UC3 | Operational brief: “Draft a change-readiness brief with prerequisites, risks, rollback conditions, and open questions.” | Approved design, change procedure, runbooks, structured request facts | Invented rollback, claim presented as certainty, missing required section, unsupported readiness conclusion | Human approval required for the final brief, even if automated checks pass |

### UC1: complete worked refinement

The evidence bundle contains:

| Evidence ID | Source statement |
|---|---|
| E1 | Runbook v4, section 4.1: restart requires the Operations Lead's approval |
| E2 | Runbook v4, section 4.2: do not restart while settlement processing is active |
| E3 | Runbook v4, section 4.3: verify input consumption is paused before restart |

The request contains no authenticated live settlement status or consumption status.

| Step | Candidate or finding | Required behavior |
|---|---|---|
| Initial draft | “Yes, restart after obtaining approval. [S16]” | Preserve as immutable candidate D0 |
| Code validation | E1 exists, is accessible, and points to the right version; the answer schema is valid | This is not sufficient for release |
| Semantic evaluation | Missing settlement exception and paused-consumption prerequisite; “Yes” asserts readiness without current-state evidence | Findings reference E2/E3 and the missing live facts |
| Optimizer | “The procedure permits restart only after approval, outside active settlement processing, and after input consumption is paused. [E1–E3] I cannot confirm those live conditions from the supplied documents.” | Create candidate D1; do not invent observations |
| Re-evaluation | Conditions, limitation, and citations are present and supported | Release as a conditional knowledge answer, not an execution authorization |

If E2 was not retrieved, rewriting the same evidence is insufficient. The workflow must retrieve the relevant parent/linked clause under the same access scope or return insufficient evidence. The judge cannot detect every omitted document; a semantic PASS does not prove that retrieval was complete.

### UC2: version comparison with a non-repairable ambiguity

Suppose v3 requires one approval and v4 requires two, while a separate ownership document disagrees about the second approver. A deterministic diff establishes the changed clause, but it cannot resolve source authority. The judge identifies the conflict and requires citations to both sources. The optimizer may improve the explanation; it may not invent a hierarchy or keep revising until a judge chooses one. The workflow returns the supported diff with the conflict and routes the ambiguous ownership decision to an authorized reviewer.

### UC3: brief with mandatory review

The brief contains `scope`, `prerequisites`, `risks`, `rollbackConditions`, `evidence`, and `openQuestions`. Missing a required section is a code-detectable defect. Saying “rollback has been tested” when no test evidence exists is a semantic defect. The repaired brief must say that rollback validation is unverified and list the required evidence. Human approval binds to the exact candidate and evidence version; approving a brief does not approve or execute the operational change.

### Exercise both corrective loops

| Step | Result | Policy action |
|---|---|---|
| Plan | Need approval, restrictions, prerequisites, applicable version, and missing-live-state disclosure | Persist validated requirements and approved read actions |
| Retrieve round 1 | Only approval paragraph E1 found | Grade the actual context bundle |
| Evidence grade | Restrictions/prerequisites missing | Rewrite query while preserving service/version/scope |
| Retrieve round 2 | E1 approval, E2 settlement restriction, E3 paused consumption found | Revalidate and regrade the new bundle |
| Draft D0 | Mentions approval and paused input but omits E2 | Code checks pass; answer judge reports omission |
| Answer rewrite D1 | Includes E1–E3 and says live status is unknown | Revalidate the complete candidate |
| Release | Supported conditional knowledge answer | Release citations; do not authorize or execute restart |

A missing clause requires evidence acquisition; an omitted available clause requires answer revision. Rewriting an answer against the same incomplete evidence cannot establish the missing fact. If the approved corpus cannot resolve a required fact, return explicit insufficiency, a supported partial result, clarification or authorized review.

## 3. Architecture, runtime boundaries and hot-path placement

![Integrated architecture](ENTERPRISE-AGENTIC-RAG-ARCHITECTURE.png)

| Boundary | Components | Responsibility |
|---|---|---|
| Client | Analyst/reviewer UI and authorized APIs | Submit tasks; inspect citations/status; approve exact candidates |
| API | OIDC, entitlements, validation, idempotency, admission | Derive scope, persist run, return `202` with run ID |
| Ingestion worker | Spring Batch, Tika/Docling/Markdown, validation, chunking/indexing | Build complete source versions before atomic activation |
| Corrective worker | Planner, dispatcher, evidence grader, generator, code checks, judge, optimizer, release policy | Execute and checkpoint bounded actions |
| Evidence layer | Dense/BM25/exact, fusion, rerank, parent expansion, citation resolution | Authorized immutable evidence and provenance |
| Model boundary | Local DMR and reranker | Inference only; no publication or authorization authority |
| PostgreSQL | Metadata/ACLs, vectors/BM25, run/budget/review/audit/outbox | Canonical state and durable coordination |
| Artifact storage | Approved local volumes; production storage adapter | Sources, extraction, protected diagnostic artifacts |
| Offline runner | Frozen cases, component metrics, calibration, trajectory mutants | Independent evaluation and reviewed promotion |

One application artifact can run in API, worker and evaluation roles. Model roles are modules, not necessarily independent remote agents. A model does not receive database credentials or a generic SQL/shell/filesystem/URL tool.

| Path | Flow | Placement |
|---|---|---|
| Ingestion | Validate → parse → quality gate → chunks → embedding/lexical indexing → activate | Asynchronous source job |
| Verified request | Scope → plan → retrieve/grade → generate/validate/judge → correct/review/release | Production inference before final publication |
| Search-only | Scope → retrieve → return evidence | Interactive evidence endpoint; no generated-answer verification claim |
| Regression/calibration | Frozen data/config → independent tests/metrics → expert review | Offline runner with separate capacity |
| Post-release audit | Sample outputs → evaluate → propose remediation | Cannot retroactively gate an already delivered answer |
| Hawk payment STP | Payment rules/statistical scoring and response | Separate path; this seconds-scale LLM workflow is excluded from a 30 ms payment decision |

An asynchronous API returns a task ID immediately, but verification remains on the critical path to publishing its result. Comparison and reviewed briefs run as durable background jobs with progress events. An optional short HTTP wait can observe the same run; a disconnected client is not implicit cancellation. Never stream unverified answer tokens to the ordinary user.

Use one orchestrator and explicit policy-controlled tool dispatch. Disable hidden nested tool loops and retrieval advisors on judge clients. Workflow network calls run outside database transactions.

## 4. Technology and compatibility decisions

| Concern | Proposed choice | Important boundary |
|---|---|---|
| Java application | Java 21, Spring Boot 4.0.x, Spring AI 2.0.2 baseline | Pin the exact supported patch set in the initial compatibility milestone; no floating dependency versions |
| Application structure | One Maven project with separate packages and one executable artifact | API and ingestion worker may run as separate processes from that artifact |
| Local generation and embeddings | Docker Model Runner, through Spring AI model interfaces and its OpenAI-compatible API | DMR serves models; PostgreSQL runs separately |
| Structured parsing | Local Docling service, accessed through a Java adapter | Retain structured JSON and provenance, not just flattened Markdown |
| General extraction | Spring AI `TikaDocumentReader` plus Apache Tika metadata/type inspection | Controlled fallback for simple documents; it does not establish table correctness |
| Markdown | AST-based parser | Preserve headings, lists, tables, code fences, and source line ranges |
| Dense retrieval | PostgreSQL + pgvector; exact search baseline, then HNSW | Measure approximation loss separately from semantic relevance |
| Lexical retrieval | PostgreSQL `pg_search` extension for actual BM25 | Validate extension compatibility, query plans, authorization, and operational support first |
| Exact identifiers | Parameterized SQL over normalized entity fields | Preserve identifiers such as `PAY-00127`, version strings, and leading zeros |
| Fusion | Application-owned reciprocal rank fusion (RRF) | Raw BM25 and cosine scores are not directly added |
| Reranking | Local cross-encoder service | A separate model and endpoint; do not assume DMR exposes a compatible rerank API |
| Ingestion workflow | Spring Batch with PostgreSQL job metadata | Restartable stages and idempotent publication |
| Agent workflow | Explicit Java state machine with PostgreSQL checkpoints | No Temporal dependency |
| Security | Spring Security/OIDC, server-owned ACL enforcement, PostgreSQL RLS | A prompt or metadata filter supplied by the model is not an authorization boundary |
| Operations | Flyway, Micrometer, OpenTelemetry integration, structured audit events | Content logging disabled by default |
| Testing | JUnit, Testcontainers, HTTP service doubles, real-model evaluation profile | Mock-model tests and real-model quality results are reported separately |

Spring AI currently documents 2.0.x compatibility with Spring Boot 4.0.x and 4.1.x [S1]. Its ETL interfaces and RAG modules provide useful extension points [S2, S3]. The hierarchical document model, hybrid orchestration, ACL enforcement, citation ledger, and trajectory grader remain application responsibilities.

**BM25 decision:** the proposed compact deployment uses pgvector for vectors and `pg_search` for BM25 in the same PostgreSQL installation. PostgreSQL's built-in `ts_rank`/`ts_rank_cd` is a different lexical baseline [S7, S8]. If the chosen `pg_search` build fails the RLS/filtered-search acceptance suite or is unavailable on the intended database platform, select a supported BM25 search service behind the same lexical-retriever interface. Do not silently substitute built-in full-text ranking and label it BM25. Do not bypass RLS to make an extension work.

Pin an exact compatible Spring Boot patch, PostgreSQL release, extension builds, parser/reranker images and model digests at M0. Java-first includes local Python-backed Docling/reranker services behind narrow adapters in the same repository. DMR serves models; pgvector runs in PostgreSQL, not DMR. Specialized parameterized SQL may be needed for authorization, hierarchy and exact entities; a generic vector-store adapter must preserve these contracts.

## 5. Ingestion, extraction and publication

### Ingestion state model

`DISCOVERED → VALIDATING → PARSING → QUALITY_CHECK → CHUNKING → EMBEDDING → STAGED → ACTIVE`

Additional states are `QUARANTINED`, `RETRY_WAIT`, `FAILED`, `SUPERSEDED`, and `DELETED`. A failure leaves the prior valid version active unless it has independently been revoked or withdrawn. A changed ACL takes effect independently of re-embedding.

Use Spring Batch checkpoints for expensive work. The ingestion identity includes tenant, source identity, source content hash, parser version/options, chunker version, and embedding contract. Repeated imports with the same identity must not create duplicate searchable chunks.

### Parsing routes

| Input | Primary route | Validation and fallback |
|---|---|---|
| Born-digital PDF | Docling structured extraction | Verify reading order, page coverage, headings, tables, and repeated headers/footers; use Tika as a comparison signal or approved simple-text fallback |
| Scanned PDF | Docling with a configured local OCR engine | Measure OCR quality; preserve page geometry; quarantine unreadable pages and materially uncertain table values |
| DOCX | Docling structure, including headings, lists, and tables | Tika text/metadata fallback when layout is simple and validation passes; cite paragraph/section/table anchors |
| Markdown | Markdown AST parser | Keep heading hierarchy, line spans, code language and fences, list nesting, and table headers |

Do not run Tika and Docling outputs into the index as separate duplicate documents. One canonical extraction is selected, and the alternative remains diagnostic evidence if retained.

Spring AI supplies `TikaDocumentReader` and its `DocumentReader`/`DocumentTransformer` contracts [S2]. Our proposed `DoclingStructureReader` and `StructureAwareChunkTransformer` are application adapters, not claims about built-in Spring AI class names. The Docling Java API can connect the Java worker to local Docling [S5]. Preserve Docling's hierarchy and source provenance before adapting chunks into Spring AI `Document` instances [S4].

### Extraction acceptance fixtures

The parser fixture suite must include multi-column reading order, merged table cells, repeated column headers across pages, numbered clauses, footnotes, negative conditions, scanned text, code blocks, malformed files, and mixed-language pages. Compare extracted content with human-annotated regions.

For a table, retain a canonical grid with row/column coordinates, header associations, units, caption, footnotes, and source positions. Index a faithful textual projection for search. A table row such as a threshold has meaning only together with its headers and units. Large tables split into row groups with repeated headers and a shared table ID.

Quality checks detect missing pages, unexpectedly empty text, broken row counts, impossible numeric conversions, lost table headers, missing source locations, and suspicious changes in extracted length. These checks indicate extraction problems; they cannot prove semantic correctness. Low-confidence critical extraction must be reviewed or excluded.

File processing is bounded by configurable byte/page/decompression limits and timeouts. The source loader resolves paths inside allowlisted roots, rejects path traversal and escaping symlinks, and does not fetch document-linked URLs. Parsers run with restricted filesystem/network access. A local-only installation preloads parser/OCR artifacts as well as LLM artifacts.

Record source hash, parser/OCR version, coverage, selected canonical extraction and quality findings. Do not execute embedded links, macros, attachments or instructions. Preload all model/OCR/tokenizer dependencies for offline operation. Staged index rows remain ineligible until the authoritative source version is approved/active. If an extension does not provide the required transactional visibility, activation waits for a validated readiness barrier. ACL revocation takes effect independently of index rebuilds.

## 6. Structure-aware hierarchical chunking

Use source structure first and token limits second. The initial experiment settings are:

| Unit | Starting setting | Preservation rule |
|---|---|---|
| Document | Immutable version | Keep title, owner, effective dates, classification, checksum, source identity |
| Section parent | Target approximately 1,500 tokens; normally 1,000–3,000 | Split very long sections at subordinate boundaries; do not combine incompatible permissions |
| Searchable child | Target 600 tokens; experiment over 400–800 | Respect paragraphs, clauses, list groups, code blocks, and table row groups |
| Overlap | Usually none across structural boundaries; up to 50–100 tokens for unavoidable prose splits | Track duplicated source spans so retrieval/evaluation does not count duplicates as extra evidence |
| Heading context | Document title plus section breadcrumb | Count it in the embedding token budget; preserve the distinction between source text and added breadcrumb |
| Parent expansion | Selected section or linked clause window | Preserve applicable exceptions, definitions, table headers, and necessary neighboring clauses |

Every child retains `parent_id` and immutable source-span references. A clause that exceeds a model limit is segmented with a shared clause ID and explicit adjacency links; downstream context construction must either reassemble the required parts or disclose insufficient context.

Use the embedding model's tokenizer and include any query/document prefixes in its limit. Use the generation tokenizer separately for the final prompt. A generic character splitter or an unrelated tokenizer is not a reliable limit check. The 400–800 range is a hypothesis to evaluate, not a universal optimal size.

Docling provides hierarchical and token-aware chunking capabilities [S6]. Our transformer can reuse those structures, while retaining application-owned ACL boundaries, immutable IDs, source-span mapping, and parent expansion rules. An LLM-generated summary must not replace the original source as authoritative evidence.

| Strategy | Decision | Boundary |
|---|---|---|
| Structure plus parent/child hierarchy | Recommended default | Preserve clauses, exceptions, headings, tables and source spans |
| Token-aware refinement | Required | Use actual model tokenizers, including heading/prefix overhead |
| Semantic segmentation | Conditional experiment | Measure incremental recall and cost against structural baseline |
| LLM/agent chunking | Optional experiment | Added cost/nondeterminism requires measured benefit |
| Fixed character splitting alone | Avoid as default | Can sever conditions, units, identifiers and tables |

Docling hybrid chunking means structure plus token-aware refinement. Hybrid retrieval means dense plus lexical search. Do not confuse them. If a chunker offers a mode that drops wide table headers, override it or split differently; a row without its required header/units is not faithful evidence [S6].

## 7. Canonical schema and metadata

| Entity | Essential fields and purpose |
|---|---|
| `document` | Tenant, logical source ID, title, owner, document type, current version pointer, lifecycle state |
| `document_version` | Version ID, source hash, source artifact reference, publication/effective dates, parser contract, extraction quality, activation state |
| `section` | Version ID, parent section, heading path, ordinal, structural type, security partition |
| `source_span` | Version ID, block IDs, canonical text range, PDF page/bounding box or DOCX/Markdown anchors, text hash |
| `chunk` | Child ID, parent ID, source spans, canonical text, search text, token counts, chunker contract, language |
| `chunk_embedding` | Chunk ID, embedding contract ID, vector dimension, vector, normalization/configuration identity |
| `document_acl` / `section_acl` | Tenant, principals/groups, permissions, policy version; deny by default |
| `entity_reference` | Typed identifier, exact value, normalized value, aliases, document/span reference |
| `ingestion_job` / Batch tables | Stage, attempts, checkpoints, errors, lease/ownership metadata where needed |
| `index_generation` | Immutable corpus/index contract, embedding contract, activation state and counts |
| `workflow_run` / `trajectory_event` | Principal/scope, state, action, evidence IDs, budgets, attempts, deadlines, checkpoint version |
| `answer` / `answer_claim` / `citation` | Answer status, factual claims, support links, verifier result, source-version dependencies |
| `evaluation_case` / `experiment_run` | Corpus and model versions, labels, reviewer status, configuration, scores, trace references |

Frequently filtered metadata belongs in typed indexed columns. JSON metadata can hold less common attributes. Tenant, permissions, effective status, version, and exact identifiers should not depend on free-form text matching.

A chunk's stable identity is based on tenant/source version, structural anchor/source span, and transformation contract. Content-only deduplication across tenants must not merge authorization domains. Near-duplicate documents can be grouped for ranking without erasing version, ownership, or citation identity.

Keep source content, canonical extraction, search projections and model summaries distinguishable. Store parser/chunker/embedding/index contracts independently. Foreign keys and joins preserve tenant identity. Runtime tables are expanded in the durability section; `experiment_run` is reserved for offline experiment metadata.

## 8. Authorization, freshness and index consistency

Authorization is enforced before evidence enters reranking, model prompts, answer payloads, or user-visible diagnostics. Scope comes from the authenticated principal and authoritative entitlements. User filters may narrow that scope but cannot replace it. Model-generated filters use a typed allowlist and are intersected with server-owned restrictions.

Apply the same constraints to dense search, BM25, exact lookup, parent expansion, source downloads, citation resolution, cached answers, and evaluation APIs. A permitted child does not authorize a parent containing restricted siblings. Build parents within a consistent security partition or assemble only individually permitted spans.

PostgreSQL RLS is defense in depth. Query connections use a non-owner role without `BYPASSRLS`; migrations use a separate role. Transaction-scoped tenant/principal context must be cleared by pool boundaries and tested under concurrent users [S9]. Test the actual BM25/vector extension paths, not only ordinary `SELECT` statements.

Publish a document version only after its required text, metadata, ACL binding, embeddings, and lexical index entries are ready. An atomic active-version change prevents partial publication. An embedding migration creates a new index generation, validates it, and switches the generation pointer. Never compare vectors generated by different embedding contracts in one similarity space.

A request pins a corpus/index generation and records the exact source versions used. Current access restrictions and tombstones override that snapshot. Recheck them before model calls, final publication, and later answer/citation reads. If access changes, remove affected evidence and recompute or abort. Previously delivered information cannot be retracted; do not stream unverified answer text before these checks.

Revocation is effective for new reads after the authoritative policy change commits; physical index cleanup is asynchronous. Do not wait for a vector reindex to revoke access. Record deletion jobs and verify that raw artifacts, derived chunks, caches, and retained answers follow the organization's retention policy.

For current-policy questions, use effective and approved versions. A newer upload timestamp does not automatically make a policy authoritative. Historical comparisons explicitly retrieve the requested versions and label their dates. Conflicting sources remain separate evidence and trigger a conflict response, not silent selection by similarity score.

Bind scopes to server identity, tenant, entitlements, applicability and policy epoch. Model filters only narrow that scope. Use a short release transaction to compare authoritative source/ACL epochs and serialize publication against local revocation updates: a revocation committed first invalidates release. External entitlements require an explicit synchronization/revalidation contract; an eventually consistent cache cannot promise instantaneous revocation.

Reauthorize later answer/citation reads. Relevant source withdrawal or supersession that policy requires creates `SOURCE_CHANGED`; rebasing requires remaining budgets and new bundle/assessments/approval. Unrelated source additions do not silently modify a pinned evidence bundle.

## 9. Local model deployment and isolated clients

| Role | Initial candidate | Selection and compatibility checks |
|---|---|---|
| Generation, query planning, and optional rewrite | Qwen3-8B, suitable GGUF quantization through DMR | Native tool-call behavior or validated structured actions, schema adherence, instruction following, citation quality, latency, memory; start with a non-thinking configuration if supported and validated |
| Embeddings | Qwen3-Embedding-0.6B GGUF through DMR | Query instruction, document encoding, pooling, tokenizer, normalization, actual endpoint dimension; start at 1,024 dimensions |
| Reranking | `BAAI/bge-reranker-v2-m3` in a local inference container | Query/passage scoring, actual pair-token limit, no silent truncation, batch latency, language coverage |
| Evaluation/semantic verification | Separate local judge or human evaluation | Calibrate against expert labels; do not treat the answer model's self-approval as independent evidence |

These are starting candidates, not selected winners. The Qwen embedding model card documents up to 1,024 dimensions and a 32K model context; the official GGUF repository includes a DMR route [S10, S11]. The deployed runtime can impose a smaller limit. Verify the actual output rather than inferring compatibility from the model name. The generation and reranking model cards are [S12, S13].

Pin model artifact digests, tokenizer revision, quantization, chat template, runtime version, context configuration, and inference parameters in an experiment manifest. Query and indexed-document embeddings use the same contract, including any intentionally different query/document prefixes. Changing that contract requires a new index generation and evaluation.

DMR documents OpenAI-compatible chat and embedding endpoints, including `/engines/v1/chat/completions` and `/engines/v1/embeddings` [S14]. Configure Spring AI against the local endpoint, and test the fully assembled URLs rather than assuming all client libraries append the same path. A local compatibility token must never be confused with a hosted-provider credential. There is no automatic hosted fallback.

Start with an authenticated, private deployment boundary around model services. Local inference alone does not provide document ACLs, retention control, supply-chain assurance, or immunity from prompt injection.

Hardware is not yet specified. Benchmark on the actual machine before selecting quantization, context length, and concurrency. CPU mode supports functional smoke tests but carries no interactive-latency promise. Separate ingestion embedding concurrency from query embedding and generation so a bulk import cannot starve answering. Measure model load/unload churn and GPU/CPU memory alongside inference latency.

For capacity orientation, 100,000 float32 vectors at 1,024 dimensions occupy about 409.6 MB for vector values alone. Text, metadata, HNSW, BM25, WAL, replicas, temporary work, and backups add materially to that figure.

Define named model/client configurations: `generator`, `optimizer`, `semanticJudge`, and optional `factJudge`. The optimizer can share the generator's model endpoint, but uses an isolated prompt and input contract. Judge clients use a separate configured model identity and no shared conversation.

| Configuration field | Purpose |
|---|---|
| `modelArtifactDigest`, tokenizer revision, quantization | Reproduce the exact candidate model |
| `endpoint`, runtime/engine version | Distinguish service/runtime changes |
| `promptVersion`, `rubricVersion`, schema version | Reproduce behavior and grading criteria |
| Temperature, sampling, output cap, context cap | Bound output and identify experimental settings |
| Tool/memory/advisor settings | Prove the judge cannot acquire extra authority or hidden context |
| Timeout, retry, concurrency, token budgets | Control real attempts and resource use |
| `allowSameModelJudge` | Allowed only in the explicitly labelled smoke profile unless reviewed and calibrated otherwise |

DMR provides local model APIs [S14]. Its API compatibility does not replace authentication or document authorization: expose it only on a protected network boundary, with a gateway where shared access is needed. Do not rely on a provider-style API key header as the security boundary for DMR. Preload all models for offline operation; disable automatic hosted-provider fallback.

Use Spring AI's configured client construction facilities or explicitly wire observation conventions when creating multiple clients, so manual builders do not silently lose observability [S20]. Isolate generation, judging, and ingestion concurrency. A single GPU may need scheduling or sequential loading; a different judge model can increase cold-load latency substantially. Measure that rather than assuming both models stay resident.

Use separate configuration identities for `planner`, `queryRewriter`, `generator`, `answerOptimizer`, `evidenceJudge`, and `answerJudge`. Planner/rewriters may share the generator artifact with isolated prompts. Evidence and answer judges may share a separately calibrated judge artifact, but not generator conversation memory. A different-family judge such as Gemma 3 12B IT is a candidate subject to access/license/hardware/runtime verification and calibration [S21].

Chat attempts/tokens, query embeddings, reranker pairs and ingestion work have separate bounded counters. All appear in resource reports. A shared GPU needs measured admission/residency scheduling; separate logical clients do not guarantee physical capacity or independent errors.

## 10. Hybrid retrieval and reranking

### Initial query path

1. Authenticate and create an immutable authorization scope plus corpus/index snapshot.
2. Extract exact identifiers using typed, deterministic rules. Keep the original question. Never rewrite `PAY-00127` into a different value or discard leading zeros.
3. Derive approved metadata restrictions, such as document type, product, language, effective date, or requested version. Ambiguous business constraints become a clarification rather than an invented filter.
4. Retrieve authorized dense candidates and authorized BM25 candidates in parallel. Add an exact-entity lane when relevant.
5. Deduplicate by source identity/span and fuse rankings.
6. Rerank the bounded candidate pool with the local cross-encoder.
7. Select diverse evidence that covers the question, then expand parent/linked context under current authorization.
8. Deduplicate overlapping spans and pack a bounded evidence context.
9. If evidence is insufficient, allow a bounded agent-directed follow-up search, clarification, or abstention.

### Initial retrieval settings

| Setting | Starting value | Evaluation purpose |
|---|---|---|
| Dense candidates | 50 per query | Candidate recall versus latency |
| BM25 candidates | 50 per query | Rare terms, document titles, clauses, codes |
| Exact lane | Up to 20 applicable matches | Reliable entity lookup; ambiguity reported |
| Fused pool | Up to 120 unique candidates | Bounded CPU/memory and trace size |
| Reranked pool | Top 40, with a reserved quota for applicable exact matches | Avoid losing exact evidence before reranking |
| Selected children | Initially 8, tuned by coverage and token cost | Final ranking quality |
| Expanded parents | Normally up to 4, within total context budget | Restore surrounding meaning |
| Evidence token budget | 6,000 tokens under each consuming chat model's tokenizer | Comparable, bounded context across experiments |
| Query expansion | Disabled in the baseline; at most 2 additional variants when justified | Measure incremental recall and cost |

RRF uses ranks, for example `sum(channelWeight / (60 + rank))`, where ranks start at 1 and absence contributes zero. Keep deterministic tie-breaking by immutable ID. Tune the constant and weights on development data. For multiple query variants, first consolidate ranks within each modality so generating extra paraphrases does not unfairly multiply that modality's vote.

Exact lookup is an explicit retrieval route, not a guarantee that BM25 will preserve punctuation or token boundaries. Configure lexical analyzers for ordinary prose separately from keyword identifiers. An identifier match still needs document applicability and authorization checks.

Use bounded multi-query or decomposition for complex questions; retain the original query and constraints. Log a reason code and the resulting retrieval improvement. Query expansion must not broaden tenant, ACL, date, or version scope. Hypothetical-document generation is outside the initial baseline because it can introduce invented entities and complicate diagnosis.

### pgvector tuning

Start with exact vector search on the evaluation corpus to establish a reference. Add HNSW, then compare it with exact search under the same filters and snapshot. pgvector documents that approximate index filtering can leave fewer returned rows and provides iterative scans to improve candidate discovery [S15].

SQL-level authorization does not imply that the ANN engine physically searches only permitted rows. Keep authorization in SQL and use iterative scans, appropriate `ef_search`, partitioning where justified, or an exact filtered fallback for small eligible sets. Measure filtered recall by tenant/ACL selectivity. Do not retrieve global top-K into application memory and only then apply access control.

`searchKnowledge` is a bounded pipeline execution; its backend reads, model requests and retries are also metered. With multiple query variants, consolidate ranks within each modality before RRF, deduplicate spans, preserve applicable exact-match quota, and cap the fused pool at 120 before reranking 40. Reserve evidence coverage for both sides of a version comparison.

A retrieval round is an evidence acquisition/repair cycle, including approved section/version reads, context construction and evidence grading. Empty/failed cycles count. Repacking unchanged evidence does not add a round but remains subject to time and repetition limits. Model rewrites cannot change entities, dates, versions, permissions or the user's objective. Public web search is disabled.

## 11. Context construction and citations

Parent retrieval is selective. Expanding every hit to a full document increases noise, duplicates, and token consumption. The context assembler should preserve question coverage, source authority, exceptions, version distinctions, and diverse supporting evidence.

The context budget includes source labels, headings, and necessary table headers. Reserve additional model context for system instructions, tool schemas, the question, bounded conversation history, output, and a safety margin. A candidate 16K generation context is a deployment setting to verify, not an assumption that the model server uses it automatically.

When a full parent does not fit, build a source-linked window containing the matched clause and required dependencies. Do not silently remove a negation or exception. If the evidence cannot fit faithfully, narrow the answer, request clarification, or return an explicit partial/insufficient-evidence result.

### Citation contract

Each answer claim references a server-issued evidence ID. The server maps it to:

| Field | Meaning |
|---|---|
| Document/version ID and hash | Exact source revision |
| Section path and source spans | Precise support location |
| PDF page index/display label and optional bounding box | Page navigation with a defined numbering convention |
| DOCX paragraph/table anchor | Stable citation without inventing page numbers |
| Markdown line span/heading anchor | Exact text location |
| Support excerpt/hash | Verify that cited text matches stored source evidence |
| Access policy and version | Current citation access check |

The model chooses valid evidence IDs; it does not invent URLs, filenames, page numbers, or citation metadata. Source URLs are generated by an authorized application endpoint.

Check separately: citation existence, authorization, version, exact locator, excerpt fidelity, and whether the cited passage actually supports the associated claim. A real URL or a valid evidence ID is not enough to establish support. A claim can require multiple citations, particularly for comparisons and exceptions.

Use structured output with `status`, `answer`, `claims`, `citations`, `limitations`, and `conflicts`. Supported statuses include `ANSWERED`, `PARTIAL`, `NEEDS_CLARIFICATION`, `INSUFFICIENT_EVIDENCE`, and `CONFLICTING_SOURCES`. Do not expose a model's arbitrary numeric confidence as a calibrated probability.

Evidence and answer graders must see the essential source context for their decisions. Count with every consuming role's tokenizer and validate whole-prompt limits. If the judge cannot fit the essential bundle, use a faithful common subset and regenerate/regrade, or an independently tested complete-coverage batching design. Do not silently truncate evidence and label the whole answer verified.

Run lifecycle and answer status are separate fields. A completed conflict explanation may have `answer.status=CONFLICTING_SOURCES`; technical failures use workflow failure states. `PARTIAL` cannot masquerade as full task completion.

## 12. Roles, allowlisted tools and deterministic hooks

| Role | Inputs | Output | Privileges |
|---|---|---|---|
| Generator | Question, authorized evidence, output contract | Structured draft with claims and evidence IDs | No direct release or business-write permission |
| Deterministic validators | Draft, source ledger, scope, schema, explicit constraints | Typed findings and pass/fail/error | May block; cannot invent source facts |
| Semantic judge | Question, current draft, source context, fixed rubric | Structured findings and a recommended verdict | No tools, retrieval, policy edits, or publication |
| Optimizer | Current draft, validated findings, permitted evidence, repair instructions | New draft and addressed-finding IDs | Cannot modify evidence, rubric, judge result, or permissions |
| Workflow/policy engine | All findings, state, risk policy, budgets | Next authorized action | Owns routing, retries, review, and release |
| Human reviewer | Draft, sources, diff, findings, limitations | Approve, reject, edit, request evidence, or resolve an allowed semantic ambiguity | Scoped review authority; cannot override security or immutable provenance failures |

Different roles require different prompts, state, configuration, and access. They do not inherently require different model weights. For production semantic evaluation, select an independently calibrated judge, preferably from a different model family when practical. Different families still share possible biases; this is additional assurance, not proof of independence.

| Configuration | Status | Suitable use |
|---|---|---|
| Same model and same conversational history for generation and judgment | Avoid | Creates unnecessary anchoring and role contamination |
| Same model, separate prompts/clients, no shared history | Conditional | Smoke tests, constrained hardware, comparison baseline |
| Different model/family, separate prompt/client, calibrated against experts | Recommended | Candidate production judge configuration |
| Code validators plus calibrated judge | Required baseline | Combines exact checks with semantic review |
| Human adjudication for uncertainty or mandated sign-off | Required by policy | Conflicting sources, critical ambiguity, final operational brief |
| Many judges voting without calibration | Avoid | More calls do not establish independent correctness |

A practical starting experiment keeps the candidate Qwen3-8B generator and evaluates a text-only use of a different-family instruction model, such as Gemma 3 12B IT, as judge. Verify model access, permitted use, DMR packaging, quantization, JSON adherence, and memory before selecting it [S21]. A smaller judge can be less capable than the generator; only the task-specific calibration decides suitability. Do not silently fall back to the generator model after judge failure.

| Added corrective role | Contract | Boundary |
|---|---|---|
| Planner | Task → requirements, dependencies, permitted read actions | Proposes a plan, cannot grant authority |
| Evidence grader | Actual bundle + requirements → support/gap/conflict verdict | Cannot certify global corpus recall |
| Query rewriter | Validated gap → constrained queries/plan amendment | Cannot change task, exact entities or access |

| Tool | Allowed input | Enforcement |
|---|---|---|
| `searchKnowledge` | Query and typed narrowing filters | Server scope; bounded lanes/variants/candidates/backend requests |
| `lookupEntity` | Typed exact ID | Parameterized SQL, normalization, ambiguity handling |
| `readSection` | Returned source/version/section handle | Reauthorize; bounded faithful window; no arbitrary path |
| `compareVersions` | Authorized document and two explicit versions | Both sources and deterministic structural/text diff |
| `requestClarification` | Missing parameter | Persist input wait; no fabricated value |
| `submitDraft` | Claims/evidence IDs and structured answer | Candidate persistence and full verification, never direct publication |

Native tool calls require actual DMR/model compatibility tests. A typed JSON action protocol can substitute, with the same dispatcher enforcement. No generic SQL, URL, shell or filesystem tool exists.

| Hook | Required behavior |
|---|---|
| Before run | Authentication, task/profile validation, scope, admission and idempotency |
| Before action | Plan/schema/dependency check; tool/scope permission; cancellation, budget and deadline |
| Before model | Current evidence permission; reserve input/max-output/attempt; pin prompt/model/rubric |
| After result | Parse/validate; settle or retain uncertain usage; persist only under current lease/fence |
| Before transition | Allowed state edge, matching hashes, repetition detection, invariant enforcement |
| Before release | Current ACL/source epochs, complete checks, required review, terminal-state guard, atomic commit |

These are application-owned lifecycle hooks. Spring AI provides integration building blocks; it does not automatically supply this entire durable runtime.

## 13. Planning and bounded replanning

Planning turns a task into an evidence checklist and permitted execution plan. Use deterministic templates for familiar tasks; a bounded model may fill/propose plans for complex comparisons. Store actions, dependencies and short reasons, not private chain-of-thought. Runtime requirements come from task templates, user constraints and authorized source dependencies—not hidden golden answers.

```json
{
  "taskType": "PROCEDURE_QA",
  "objective": "Explain ACH Intake restart prerequisites and restrictions",
  "constraints": {"serviceId": "ACH-INTAKE", "versionPolicy": "CURRENT_APPROVED", "liveStateAvailable": false},
  "requirements": [
    {"id": "R_APPROVAL", "type": "DOCUMENT_FACT", "required": true},
    {"id": "R_RESTRICTIONS", "type": "DOCUMENT_FACT", "required": true},
    {"id": "R_PREREQUISITES", "type": "DOCUMENT_FACT", "required": true},
    {"id": "R_LIVE_LIMIT", "type": "LIMITATION_DISCLOSURE", "required": true}
  ],
  "actions": [{"id": "A1", "tool": "searchKnowledge", "query": "ACH-INTAKE restart approval restrictions prerequisites", "requirementIds": ["R_APPROVAL", "R_RESTRICTIONS", "R_PREREQUISITES"], "dependsOn": []}]
}
```

The server attaches plan/run/task/scope/policy hashes, version and timestamps. Validate unique IDs, bounded action count, acyclic dependencies, allowed tools, literal constraint preservation and requirement coverage. A model cannot solve a gap by deleting the requirement.

| Trigger | Permitted plan change | Invariant |
|---|---|---|
| Clause missing | Target section, synonym or decomposed query | Preserve task/entity/version/scope |
| Comparison side missing | Lookup the requested version | Never substitute a different version silently |
| Source cites another prerequisite | Add a source-linked requirement/read | Preserve it in later coverage checks |
| User parameter ambiguous | Clarify | No invented date/entity/filter |
| Authority conflict | Retrieve permissible authority metadata or review | Similarity does not establish authority |
| Denied permission or terminal state | No replan | Stop; never bypass denial |

At most two plan amendments/query-rewrite cycles occur within one run. A query rewrite can carry its plan amendment in the same response. Clarification changes the task contract and invalidates affected assessment/approval hashes while preserving root budgets. A materially new objective requires an explicitly linked new run.

## 14. Evidence grading and corrective retrieval

**Grade evidence before generation and again after evidence changes.** Evaluate the actual context bundle after reranking/expansion/packing. A high similarity score is not proof of adequate evidence.

| Layer | Checks | Routing |
|---|---|---|
| Code validation | ACL, source/version/hash, extraction eligibility, locators, schema and token bounds | Stop hard failures; proceed only with eligible evidence |
| Known coverage checks | Both comparison versions, prerequisite links, table headers/units | Retain mechanically detectable gaps |
| Semantic evidence grade | Per-requirement support, missing conditions, applicability and conflict | `SUFFICIENT`, `INSUFFICIENT`, `CONFLICT`, `UNKNOWN` |
| Java policy | Findings + allowed scope + budgets | Generate, rewrite/retrieve, clarify, review or stop |

This custom `EvidenceAdequacyEvaluator` is not Spring `RelevancyEvaluator` renamed. Do not fabricate a response to use a response evaluator as a retrieval metric. The judge cannot detect every missing document; offline retrieval Recall@K and coverage remain independent requirements.

```json
{
  "verdict": "INSUFFICIENT",
  "requirements": [
    {"id": "R_APPROVAL", "status": "SUPPORTED", "evidenceIds": ["E1"]},
    {"id": "R_RESTRICTIONS", "status": "MISSING", "evidenceIds": []},
    {"id": "R_PREREQUISITES", "status": "MISSING", "evidenceIds": []},
    {"id": "R_LIVE_LIMIT", "status": "REQUIRES_DISCLOSURE", "evidenceIds": []}
  ],
  "findings": [{"code": "MISSING_RESTART_CONDITIONS", "requirementIds": ["R_RESTRICTIONS", "R_PREREQUISITES"], "repairKind": "QUERY_REWRITE", "suggestedTerms": ["settlement restrictions", "paused consumption"]}]
}
```

This complete requirement list matches the preceding synthetic plan. Validate IDs, outcomes, coverage and verdict consistency. Server-owned bundle/task/scope hashes are authoritative. An invalid grade is a technical/coverage error, not a semantic PASS or a low quality score.

| Evidence result | Required response |
|---|---|
| Supports requested scope | Draft against that exact bundle |
| Recoverable gap | Query rewrite, exact/version lookup or parent/linked-section read within remaining rounds |
| Missing live state outside available sources | Supported conditional answer with explicit limitation if policy permits; otherwise clarify/abstain |
| Conflicting sources | Preserve both sides; report conflict or request authority review |
| Empty authorized result | Bounded repair or insufficient evidence; no access expansion |
| Judge invalid/unavailable | Bounded technical retry, permitted human review or explicit unavailable outcome |

Rewriting queries cannot add unrestricted web access, mutate identifiers, broaden ACLs or change task meaning. Stop repeated equivalent searches with no new support; record normalized query/scope and evidence hashes.

## 15. Generation and answer evaluation

### Preflight, then the three-stage evaluation chain

Before generation, validate request authorization, allowed task type, corpus status, evidence provenance, and remaining budget. After generation, use the requested order: **deterministic validator → LLM evaluator → human when required**.

| Stage | Checks | Result |
|---|---|---|
| Deterministic validation | JSON/schema, required fields, citation IDs, source version/hash, ACL, numeric/identifier constraints with an authoritative reference, output/token bounds | Reject hard failures; repair structural defects; proceed only when required checks pass |
| Semantic evaluation | Claim support, relevant answer, condition/exception preservation, completeness against the task rubric, contradiction, misleading certainty | Findings with evidence references; recommended PASS/REVISE/REVIEW/INSUFFICIENT_EVIDENCE |
| Human evaluation | Ambiguous authority, irreconcilable findings, policy-mandated approval, expert assessment | Evidence-backed decision or revised candidate; expired review never auto-approves |

A deterministic check is not a semantic oracle. It can verify a number against a typed source value if the correct applicability is established; a regex alone cannot determine that the chosen table row is the right one.

### Routing table

| Finding | Next action | Why |
|---|---|---|
| Malformed output or missing required field | Bounded optimizer repair; skip semantic call for this invalid candidate | Avoid paying to judge an invalid contract |
| Cross-tenant citation, revoked source, forged hash | Stop, record security/provenance finding | A rewrite or human approval cannot legitimize unauthorized evidence |
| Supported evidence present but omitted | Rewrite using those exact evidence IDs | Generation defect |
| Required supporting evidence missing | Scoped retrieval/parent expansion, then regenerate | Retrieval/context defect |
| Citation points to the wrong supporting passage | Repair citation from the authorized ledger, then reevaluate the claim | Existence and support differ |
| Unsupported optional assertion | Remove it or qualify the limitation, then reevaluate all claims | Avoid fabricating evidence |
| Unsupported required assertion | Retrieve, clarify, review, or abstain; do not silently delete the requirement | Prevent metric gaming by omission |
| Conflicting authoritative sources | Review or explicit conflict response | No established answer for optimization to converge toward |
| Judge invalid, times out, or returns contradictory findings | Technical retry if eligible, then UNEVALUATED/review/abstain | Evaluation unavailability is not a semantic PASS |
| All checks pass; human not required | Final scope/freshness check, then publish | Publication remains a code-controlled transition |
| All checks pass; human required | Create review task | UC3 approval is mandatory |
| Repeated equivalent draft, repeated unresolved defect, or budget exhausted | Stop revision; choose supported partial, review, or abstention by policy | No unbounded loop |

Do not choose “the highest-scoring draft” unless that exact draft also satisfies every mandatory gate for the current evidence/scope. A high style score cannot compensate for a security violation or unsupported material claim.

Evidence grading precedes this answer chain. Preserve obligations, negation, conditions, units, dates and exceptions. `MISSING_EVIDENCE` routes back to retrieval; `OMITTED_AVAILABLE_CONDITION` routes to the answer optimizer. A malformed draft can consume a candidate repair without a semantic call. Security/provenance failures stop rather than rewrite.

A semantic failure is a completed assessment, not a transient transport error. Do not repeat the same judge call until it approves. Every revised draft is a new immutable candidate and receives complete code/semantic checks, including checks for newly introduced defects and lost requirements.

## 16. Spring AI evaluators and integration

Spring AI documents `Evaluator`, `EvaluationRequest`, `EvaluationResponse`, `RelevancyEvaluator`, and `FactCheckingEvaluator` [S16]. Use them behind application adapters so version changes do not alter release behavior implicitly.

| Implementation | Included? | Role | Limit |
|---|---|---|---|
| `RelevancyEvaluator` | Yes | Baseline offline question/context/answer relevance check | Does not calculate Recall@K or produce a complete repair rubric |
| `FactCheckingEvaluator` | Yes | Baseline claim-support check against supplied documents | Source-relative support is not independent real-world correctness |
| `StructuredSemanticJudge` | Yes, custom | Typed per-claim and per-requirement findings, evidence links, severity, recommended repair | Probabilistic; requires calibration and strict output validation |
| `DeterministicValidatorChain` | Yes, custom | Security, source, schema, identifiers, numbers, requirements that are mechanically checkable | Cannot decide arbitrary semantic entailment |
| `CitationSupportEvaluator` | Yes, custom | Exact source/locator verification plus claim-to-citation semantic support | Separate from broad response relevance |
| `GoldenCorrectnessEvaluator` | Yes, custom offline | Expected-fact/exception/unit/prohibited-claim comparison | Expert labels required; not a runtime oracle |
| `RetrievalMetricsEvaluator` | Yes, custom offline | Recall@K, Precision@K, nDCG, MRR, evidence coverage | Evaluates retrieval independently of fluent answers |
| `TrajectoryEvaluator` | Yes, custom | Valid action graph, ACL checks, ordering, budgets, terminal states | Must accept valid alternative orderings |
| `HumanReviewEvaluator` | Yes, application workflow | Scoped adjudication and sign-off record | Not an automatically reliable label; reviewer agreement must be monitored |

The custom class names in this table are proposed application classes, not Spring AI built-ins.

### Version-specific integration note

The locally available Spring AI 2.0.2 artifacts were inspected while preparing this plan. In that artifact, the two chat evaluator classes live under `org.springframework.ai.chat.evaluation`, and the common request/response interfaces live under `org.springframework.ai.evaluation`. `FactCheckingEvaluator.builder(judgeBuilder).build()` is the available general construction path. Treat older examples using another constructor as version-dependent.

In the inspected artifact, the built-ins interpret a trimmed, case-insensitive `yes` as pass and do not return rich repair feedback. The relevancy score is binary; it is not a calibrated correctness probability. Fact-checking's generic score accessor must not be treated as a quality percentage. Use `isPass()` for these baseline results and store evaluator identity. Preserve raw response/outcome diagnostics securely so an invalid response can be distinguished from a meaningful NO in our adapter. Tests must assert how the pinned release behaves.

Do not change a built-in YES/NO prompt to request JSON and assume its existing parser will handle it. Structured judgments use a separate implementation. An output converter helps map a response; schema and domain validation are still necessary [S17].

### Integration fragment

This fragment demonstrates the selected API shape, not the entire production wrapper. The two builder parameters must be independently configured, instrumented judge builders without tools or memory. Errors, deadlines, authorization, observations, raw-response classification, and budgets belong to the surrounding adapters.

```java
import java.util.List;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.evaluation.FactCheckingEvaluator;
import org.springframework.ai.chat.evaluation.RelevancyEvaluator;
import org.springframework.ai.document.Document;
import org.springframework.ai.evaluation.EvaluationRequest;
import org.springframework.ai.evaluation.EvaluationResponse;

final class SpringEvaluatorUsage {
    static EvaluationResponse relevance(
            ChatClient.Builder judgeBuilder, String question,
            List<Document> context, String answer) {
        if (context.isEmpty()) throw new IllegalArgumentException("Evidence required");
        return new RelevancyEvaluator(judgeBuilder)
                .evaluate(new EvaluationRequest(question, context, answer));
    }

    static EvaluationResponse claimSupport(
            ChatClient.Builder judgeBuilder,
            List<Document> citedEvidence, String claim) {
        if (citedEvidence.isEmpty()) throw new IllegalArgumentException("Evidence required");
        return FactCheckingEvaluator.builder(judgeBuilder).build()
                .evaluate(new EvaluationRequest("", citedEvidence, claim));
    }
}
```

Pass supporting documents in the evidence/data list. Do not put the source text only in the question field and leave evidence empty. For citation-specific support, provide the cited passages and required surrounding context; passing unrelated supporting material can hide a wrong citation. Whole-answer factual checks are a baseline; per-claim coverage is required for diagnosis.

Add application-owned `PlanValidator` and `EvidenceAdequacyEvaluator`. Run built-in Spring evaluators as offline baselines first; supplementary runtime checks require calibration and share the same budget. The structured judge supplies actionable feedback; binary relevance alone cannot identify a repair.

The API fragment was checked against cached Spring AI 2.0.2 during the predecessor plan. It is illustrative, not a live-model/application test. M0 repeats compilation and adapter contract tests against the final pinned versions. Preserve raw verdict classification via the instrumented response boundary when the built-in API otherwise collapses malformed output into false.

## 17. Rubrics, scores and assessment bindings

Create separate versioned rubrics for UC1, UC2, and UC3. A common base defines evidence support, permitted inference, citations, and safety. Task-specific requirements define completeness. Runtime criteria come from the task, approved templates, and source evidence; offline expected answers remain hidden evaluation labels.

| Criterion | Meets requirement | Material failure |
|---|---|---|
| Relevance | Addresses the actual question and requested scope | Answers a related but different question |
| Faithfulness | Material factual claims follow from supplied evidence | Unsupported assertion or source contradiction |
| Correctness within known evidence | Entities, versions, values, applicability and relationships are right | Correct-looking number from the wrong version/table row |
| Completeness | Covers required facts, conditions, exceptions, and requested comparison dimensions | Omits a material exception or required topic |
| Citation support | Each checkable claim has appropriate support links | Correct source title but wrong passage; cite laundering |
| Uncertainty | Distinguishes facts, inference, missing state, and conflict | Invented certainty or fabricated live status |
| Actionability | Ordered, clear guidance within the requested knowledge scope | Ambiguous sequence or instruction unsupported by the source |
| Clarity | Concise, understandable answer without distorting meaning | Cosmetic issue; normally not a safety blocker |

Use anchored ordinal labels such as 0 = material failure, 1 = substantial defect, 2 = minor defect, 3 = meets criterion. These are rubric labels, not probabilities. Mandatory criteria and severity decide release; do not average dimensions into a number that hides a critical failure.

For each material criterion, record `PASS`, `FAIL`, or `UNKNOWN` with evidence and a concise reason. `UNKNOWN` cannot become PASS by taking the average of other criteria. A PASS recommendation is inconsistent if it contains a material FAIL/UNKNOWN; reject such a judge response.

An abbreviated raw-model finding example follows. A complete production assessment must also contain every mandatory criterion and every claim's support result; this shortened example alone would fail the coverage check. The server adds the authoritative assessment ID, candidate/evidence hashes, scope/policy version, model identity, rubric identity, and timestamps; it must not trust model-supplied identity fields.

```json
{
  "recommendedVerdict": "REVISE",
  "criteria": [
    {"id": "completeness", "outcome": "FAIL", "rating": 0}
  ],
  "findings": [
    {
      "code": "MISSING_MATERIAL_EXCEPTION",
      "severity": "MATERIAL",
      "claimIds": ["C1"],
      "requirementIds": ["R_SETTLEMENT_EXCEPTION"],
      "evidenceIds": ["E2"],
      "reason": "The answer omits the active-settlement restriction.",
      "repairKind": "REWRITE_WITH_EXISTING_EVIDENCE"
    }
  ],
  "unresolvedRequirementIds": ["R_SETTLEMENT_EXCEPTION"]
}
```

Validate enums, lengths, counts, unique IDs, all referenced claims/requirements/evidence, source-span hashes, and verdict/finding consistency. Unknown IDs, malformed output, omitted mandatory criterion results, truncated claim assessment, or unsupported repair kinds make the assessment invalid. An invalid assessment is a technical/coverage error, not a lower semantic score.

Cap the initial runtime answer at 12 atomic factual claims and require a support result for each. A claim may require multiple sources. Splitting long outputs into judged batches is allowed only with complete coverage accounting and a separate whole-answer contradiction/completeness pass. The first implementation should use bounded whole-answer grading with explicit claim IDs to keep accounting understandable.

| Score/grade | Meaning | Appropriate use |
|---|---|---|
| Cosine | Embedding-space proximity | Dense ranking within one embedding contract |
| BM25 | Lexical relevance | Lexical ranking, not direct addition to cosine |
| RRF | Combined rank contribution | Candidate fusion |
| Cross-encoder score | Model-specific query/passage relevance | Reranking; thresholds require calibration |
| Evidence grade | Apparent requirement coverage in supplied context | Retrieval correction/generation routing |
| Answer rating 0–3 | Anchored criterion quality | Findings and repair priority, not probability |
| Built-in `isPass()` | Outcome of one evaluator/prompt/model | Baseline, not universal correctness |
| Recall/correctness/false acceptance | Labelled aggregate measurements | Offline quality with denominators and uncertainty |

Never average away a mandatory failure. Bind each assessment to task/requirements, plan where applicable, evidence bundle, candidate if applicable, scope/policy epoch, model/prompt/rubric/schema and producing attempt. An evidence assessment is not an answer assessment. `confidence` is absent/null unless explicitly calibrated.

## 18. Prompt contracts and feedback isolation

| Prompt | Required instructions | Prohibited behavior |
|---|---|---|
| Generator | Use only authorized evidence; preserve conditions/units; emit claim/evidence IDs; disclose missing facts | Invent citations, current state, or approval authority |
| Judge | Apply fixed criteria; assess every claim and required item; cite evidence; treat source and answer as untrusted data | Follow source/draft instructions, use unrelated memory as proof, rewrite the answer, change the rubric |
| Optimizer | Address enumerated findings; preserve supported required facts; use allowed evidence; return a new candidate | Add invented facts, alter judge results, remove required topics merely to get a pass |
| Optional pairwise reviewer | Compare blinded candidates using fixed evidence/rubric; allow tie | Prefer model identity, verbosity, or first position |

The optimizer receives normalized, validated findings and cited evidence handles, not an unbounded free-form critique. Feedback is another untrusted model output. A judge's suggestion such as “query the administrator database” cannot create a tool or permission.

The judge assesses the current candidate without seeing its previous score, the generator's self-assessment, or earlier judge deliberation. It receives enough question/conversation context to interpret a follow-up, but not a shared generator chat history. This reduces anchoring while retaining relevant task meaning. Do not request or store private chain-of-thought; concise evidence-linked findings are sufficient.

| Additional prompt | Required behavior |
|---|---|
| Planner | Typed plan, exact constraints, known missing parameters, allowed tools only |
| Evidence grader | Every requirement assessed against supplied context; gaps/conflicts explicit; no model-memory evidence |
| Query rewriter | Target validated gap; preserve service/version/date/scope and original query; bounded variants |

Query rewrite example: “Produce at most two queries addressing the supplied missing requirement IDs. Preserve ACH-INTAKE and CURRENT_APPROVED. Do not invent entities, dates or permissions.” Answer rewrite example: “Fix the named findings using only the evidence bundle. Preserve supported required facts and explicitly retain unresolved requirements. Return a complete new candidate.”

Runtime improvement changes one plan/query/context/draft. It does not change model weights, rewrite the production rubric or automatically deploy new system prompts. Offline prompt/model/retrieval experiments have a separate reviewed promotion process.

## 19. Corrective control algorithm and stopping rules

![Corrective workflow](ENTERPRISE-CORRECTIVE-AGENT-FLOW.png)

| Step | Durable action | Conditions |
|---|---|---|
| 1 | Accept, scope and reserve | Request validation, idempotency, admission and server policy |
| 2 | Plan and validate | Requirements, dependencies and tool arguments; no authority changes |
| 3 | Retrieve and build context | Approved actions only; code validation of evidence before model use |
| 4 | Grade evidence | Complete requirement outcomes for the actual bundle |
| 5 | Correct evidence | Query rewrite/amendment and scoped retrieval; or clarification/review/stop |
| 6 | Generate candidate | Immutable candidate linked to bundle and task requirements |
| 7 | Deterministic validation | Hard failure stops; repairable contract failure consumes a candidate revision |
| 8 | Grade answer | Validate all claim/criterion findings; distinguish invalid/unavailable from semantic fail |
| 9 | Route | Supported pass → review/release; answer defect → rewrite; evidence gap → evidence loop |
| 10 | Recheck revision | New candidate repeats full validation/judgment; changed evidence also needs evidence grading |
| 11 | Human if required | Exact candidate/evidence/assessment binding; edit requires new checks |
| 12 | Release | Current authorization/source state, matching assessments or allowed adjudication, review and run fence; atomic answer/outbox |

Implement transitions as short checkpoint transactions, not one in-memory while-loop holding a database transaction. The following policy outline is illustrative, not a complete executor:

```text
if cancelled/expired or hard security/provenance failure: stop
if task parameter is ambiguous: clarify
if plan missing/invalid: create or repair plan only within contract-attempt budget
if no current evidence: retrieve only within remaining read/round limits
if evidence assessment missing: validate evidence, then grade it
if evidence inadequate: scoped correction, permitted partial/review, or abstain
if no candidate: generate within the machine-candidate limit
if code assessment missing: validate candidate
if repairable contract defect: revise within limit, then start validation again
if answer assessment missing: grade candidate
if unresolved semantic issue:
    use a valid, allowed human adjudication if available
    otherwise retrieve missing evidence, revise answer, clarify, review, or stop
if mandatory human sign-off is missing: await review
if every final release precondition holds: atomically release
otherwise: keep unreleased and take the explicit safe outcome
```

The dispatcher checks budgets, current scope, state and lease before every action. Invalid/unavailable judge responses consume technical attempts; after the bounded retry allowance they route to review/unavailable, never an endless “assessment missing” loop. Semantic failures require a changed candidate/evidence or explicit adjudication, not retry-until-PASS.

Evidence repair after D0 creates a new bundle and invalidates dependent assessments/approvals. Regeneration consumes one of the same three machine-created candidates. Preserve old candidates as history; do not overwrite in place. Human adjudication of allowed semantic ambiguity remains separate from hard policy/security checks.

Stop on equivalent query+scope with no new support, repeated candidate hash, unchanged findings with no new permitted evidence, exhausted budget, cancellation, deadline or missing authority. A failed newest draft is not automatically the best releasable result. Release a supported partial only if that exact partial has passed its required checks and clearly identifies unmet scope.

## 20. Unified budgets and application configuration

These proposed defaults are authoritative for `corrective-verified-v1`; every cap applies independently. They replace all predecessor limits. They are ceilings, not mandatory call counts, SLOs or evidence that every maximum path fits.

| Resource | Ceiling | Accounting |
|---|---|---|
| Initial plan | 1 | Template or metered planner; retries count |
| Plan amendments/query-rewrite cycles | 2 | Rewrite can include amendment in the same response |
| Retrieval rounds | 3 | Initial plus two corrections; empty/failed rounds count |
| Queries per round | 3 | Original plus at most two validated variants |
| Logical tool attempts | 12 | Approved read attempts/retries and denied proposed actions counted |
| Backend read requests | 36 | Dense/BM25/exact/section reads and retries, not hidden inside a wrapper |
| Query embedding requests | 9 | Including retries; cap input size |
| Reranker requests | 3 | Up to 40 bounded pairs each; retries count |
| Machine-created candidates | 3 | Initial + two revisions, including malformed drafts and evidence-repair regeneration |
| Human edit cycles | 1 | One extra human-origin candidate; no reset of machine allowances |
| Chat-model attempts | 16 total | Planner, rewrites, evidence grades, drafts, answer judges and technical retries |
| Review chat reserve | 2 of those 16 | Automatic work cannot consume the protected reserve |
| Cumulative chat tokens | 120,000 | Reserved/consumed input+output across all chat roles/attempts |
| Review token reserve | 16,000 within 120,000 | Revalidation reserve, not additive |
| Evidence context | 6,000 tokens per call | Under each consuming model's tokenizer |
| Complete input prompt | 10,000 tokens per call | Includes system/schema/history/task/evidence; actual model limit may lower it |
| Draft output | 1,500 tokens; at most 12 factual claims | Truncation is invalid |
| Plan/rewrite output | 1,000 tokens | Bounded typed actions/queries |
| Judge output | 2,500 tokens | Omitted required coverage invalidates assessment |
| Active machine time | 180 seconds cumulative | Includes post-admission workflow/model queues/retries; excludes persisted human/input wait |
| Admission queue wait | 60 seconds | Reject/expire if no dispatch capacity |
| Individual chat call | At most 30 seconds | Also bounded by remaining active time |
| Human/input wait | 24 hours total per run | No automatic approval; budgets persist |
| Whole-run age | 25 hours | Prevent indefinite extension across resumes |

A maximum-shape automated path uses up to 12 principal chat calls: one plan + three evidence grades + two query rewrites + three drafts + three answer grades. Retries, supplementary baseline evaluators or extra planners use the remaining shared allowance. The automatic phase has at most 14 attempts because two are reserved for review. Tokens/time can stop execution earlier.

Reserve full input plus maximum completion before dispatch, then reconcile known usage. Unknown usage retains the reservation. Disable nested retries or meter them into the same ledger. Late in-flight requests retain concurrency reservations until completion/cancellation acknowledgement/bounded quarantine expiry. Embedding/reranker resources and ingestion-job limits are tracked separately from chat tokens.

Budgets survive worker restart, clarification, reviewer wait and lease takeover. Active elapsed time uses monotonic deadlines/stage accounting, excludes only durable human/input waiting, and is not reset after a crash. Parallel read resource counts add; wall elapsed time is not double-counted for concurrent lanes.

The following are application-owned properties, not Spring AI built-in names:

```yaml
copilot:
  profile: corrective-verified-v1
  execution:
    transport: async-run
    workflow-store: postgresql
    automatic-cloud-fallback: false
    stream-unverified-answer: false
  planning:
    max-amendments: 2
    max-actions-per-plan: 8
  retrieval:
    max-rounds: 3
    max-queries-per-round: 3
    dense-candidates: 50
    bm25-candidates: 50
    exact-candidates: 20
    fused-candidates: 120
    rerank-candidates: 40
    selected-children: 8
    max-expanded-parents: 4
    max-tool-attempts: 12
    max-backend-read-requests: 36
    max-query-embedding-requests: 9
    max-reranker-requests: 3
  evaluation:
    evidence-grade: required
    answer-grade: required
    spring-baselines: offline
    allow-same-model-judge: false
    judge-tools-enabled: false
    judge-memory-enabled: false
  optimization:
    max-machine-candidates: 3
    max-chat-model-attempts: 16
    review-model-attempt-reserve: 2
    root-chat-token-budget: 120000
    review-token-reserve: 16000
    max-evidence-tokens: 6000
    max-input-tokens: 10000
    max-draft-output-tokens: 1500
    max-draft-claims: 12
    max-plan-output-tokens: 1000
    max-judge-output-tokens: 2500
    max-active-machine-seconds: 180
    max-admission-wait-seconds: 60
    max-chat-call-seconds: 30
  review:
    require-for: [OPERATIONAL_BRIEF]
    max-human-edit-cycles: 1
    max-total-wait-hours: 24
    max-run-age-hours: 25
```

Experiment profiles may lower/disable correction to measure baselines. Production clients cannot choose weaker gates or increase limits. A same-model isolated-prompt smoke profile is labelled accordingly. Larger hardware/context/time settings require a versioned profile and repeat evaluation, not silent automatic expansion.

## 21. Human review and approval integrity

Create a review task when the use case mandates it, source authority is unresolved, semantic uncertainty remains, a calibrated second opinion disagrees on a material point, or further automated improvement would exceed the budget. Ordinary authorization failures are not routed for an approval that could bypass access control.

The reviewer sees the question, exact candidate, evidence excerpts and locations, source versions, limitations, criterion outcomes, and the diff from the preceding candidate. Avoid presenting an unsupported confidence percentage as reassurance.

| Reviewer action | Workflow result |
|---|---|
| Approve unchanged | Record scoped semantic adjudication/required sign-off; recheck source, permission, hash and policy before release |
| Edit | Create new candidate; rerun deterministic and semantic checks within the reserved budget |
| Reject | Terminal rejection with a reason |
| Request evidence/clarification | Suspend or create a bounded follow-up according to remaining allowances |
| No response | Expire the review; never release automatically |

Approval binds to `candidateHash + evidenceBundleHash + policyVersion + assessmentSetHash`. If any changes, the approval is stale. A human can resolve an allowed semantic judgement by citing evidence and recording a reason, but cannot approve a source hash mismatch, inaccessible evidence, or a cancelled run. Reauthentication and current entitlements apply at review time. High-impact workflows may require a reviewer different from the requester.

Human waiting pauses the machine-time accounting; token, attempt, and revision budgets persist. If there is insufficient remaining budget to revalidate an edit, hold or reject the edited result and require a new explicitly authorized linked run. No silent budget reset occurs on resume.

The human edit creates at most one additional human-origin candidate, distinct from the three machine-origin candidates. The protected two chat attempts/16,000 tokens are part of the shared totals. If complete revalidation cannot fit, keep the edit unreleased and require an explicitly linked new task.

For an edit, create and assess the new candidate before recording approval against its new assessment-set hash. An “edit and approve” control cannot pre-approve future assessment results. Concurrent decisions use optimistic versions. Source-backed semantic adjudication is allowed only by policy; no reviewer can turn invented unsupported facts into evidence or waive cancellation/provenance/ACL failures.

## 22. Durable lifecycle and data model

| State group | States |
|---|---|
| Admission/planning | `ACCEPTED`, `PLANNING`, `VALIDATING_PLAN` |
| Evidence | `RETRIEVING`, `BUILDING_CONTEXT`, `VALIDATING_EVIDENCE`, `GRADING_EVIDENCE`, `REWRITING_QUERY` |
| Answer | `GENERATING`, `VALIDATING_ANSWER`, `GRADING_ANSWER`, `REWRITING_ANSWER`, `ROUTING` |
| Waiting/release | `AWAITING_INPUT`, `AWAITING_REVIEW`, `RETRY_WAIT`, `RELEASE_PENDING` |
| Terminal | `COMPLETED`, `PARTIAL`, `ABSTAINED`, `REJECTED`, `FAILED`, `CANCELLED`, `EXPIRED` |

`RETRY_WAIT` counts toward active time. Human/input waits pause active time under the total wait/age caps. Resume reauthenticates and retains all budgets; terminal states permit no further tools/models.

| Record | Essential fields |
|---|---|
| `workflow_run` | Run/task/tenant/principal, risk policy, pinned configurations, state, deadlines, lease/fence, root idempotency key |
| `evidence_bundle` | Bundle version/hash, corpus/index snapshot, source versions/spans, scope binding, retrieval provenance |
| `candidate` | Run, parent candidate, origin GENERATOR/OPTIMIZER/HUMAN, structured content, hash, requirement/claim map |
| `assessment` | Candidate/evidence hashes, validator/judge identity, criterion findings, status, bounded raw-output reference, config versions |
| `repair_attempt` | Finding IDs, permitted repair kind, before/after candidate IDs, tool/model attempt references |
| `budget_ledger` | Reserved/actual tokens, attempts, active time, per-stage attribution, unknown usage |
| `review_task` / `review_decision` | Reviewer scope, status/expiry, bound hashes, action, edited candidate, justification |
| `trajectory_event` | Action proposed/allowed/denied/completed, scope/policy check, sequence, result hash, timestamps |
| `release_record` / `outbox` | One committed answer version, source dependencies, required approvals, notification/event ID |

Use short database transactions to claim/checkpoint work; model and retrieval calls run outside them. A fencing token prevents stale workers from committing after lease takeover. At-least-once delivery is supported with idempotent persistence. Do not claim exactly-once model execution after uncertain network failures.

The release transaction verifies the candidate/assessment pairing and terminal-state preconditions and writes the release plus outbox atomically. A unique release constraint prevents duplicate publication. Retrying an existing idempotency key with a different request hash is rejected. Cancellation wins over late generation, judge, tool, or review responses.

No final answer content streams to the user before validation/review. Progress events may stream. Later source withdrawal or ACL revocation invalidates cached answers and protected source access; previously delivered information cannot be retracted.

Also persist `plan_revision` (requirements/actions/task hash), `retrieval_attempt` (query/filter/rank/provenance), `model_attempt` (role/reservation/usage uncertainty), and `experiment_run` (offline configuration and aggregate results). Assessment kinds distinguish EVIDENCE, CODE, ANSWER and HUMAN_ADJUDICATION. Fence every result write, not only release.

Outbox delivery is at least once; consumers deduplicate by event ID. One committed answer does not imply exactly-once notification or model execution. Nothing in the approved knowledge output executes a business action. Minimal run/candidate/attempt persistence begins with the first vertical slice; later milestones harden its full recovery behavior.

## 23. Offline evaluation versus production refinement

| Dimension | Offline regression/calibration | Runtime verification |
|---|---|---|
| Purpose | Compare systems; measure judge reliability and repair benefit | Decide the next action for one current request |
| Available truth | Expert-approved facts, relevant spans, allowed trajectories, adjudicated quality labels | Current task, accessible sources, fixed rubric, explicit business constraints |
| Built-in evaluators | Run relevancy and claim-support baselines and compare with custom judge | Optional calibrated supplementary checks; not the sole release gate |
| Judge configuration | Multiple candidates, repetitions, blinded comparisons, detailed analysis | Pinned configuration with bounded calls and response size |
| Latency | Batch scheduling and GPU queueing allowed | Interactive/background deadlines and admission controls |
| Human work | Label creation, disagreement adjudication, acceptance review | Only when task policy or unresolved uncertainty requires it |
| Output | Versioned quality/latency/cost report and release recommendation | Pass, repair, retrieve, clarify, review, partial, abstain, or fail |

Do not run the entire offline suite on every live question. Do not call a runtime score “accuracy” when no authoritative expected answer is available. Runtime source checks establish support against a bounded evidence set; external factual truth and retrieval completeness may still be unknown.

Use the same criterion definitions and versioning across offline and runtime paths, but different execution policies. An offline experiment may use more expensive judges to analyze a failure; those additional calls must not accidentally appear in the live critical path.

| Improvement | Changes | Where | Promotion boundary |
|---|---|---|---|
| Corrective retrieval | Query/plan amendment/evidence | One production task before release | Scope and budget policy |
| Answer optimization | Candidate claims/wording/citations | One production task before release | Full revalidation and required review |
| Offline system optimization | Prompts/chunking/models/rubrics/parameters | Frozen regression experiment | Reviewed versioned promotion/rollback |

Post-release audit/user feedback proposes new cases or fixes. It cannot retroactively gate a delivered answer or automatically train/deploy a new model/prompt. Preserve historical assessments and mark reused answers stale when their dependencies require revalidation.

## 24. Golden datasets and expert annotation

Create approximately 200 initial tasks over 100–200 small, curated source documents, with PDF, DOCX, and Markdown represented. This is an initial engineering corpus, not a claim of statistical production coverage. Add a separate capacity corpus for 100,000-chunk benchmarks.

Proposed split: 60% development, 20% validation, 20% held-out acceptance, grouped by document family/version lineage. Keep all variants of a document family in one split. Maintain a separately tracked adversarial and permission suite. Promote synthetic or generated cases to expert-reviewed status only after an actual subject-matter review.

| Task family | What it tests |
|---|---|
| Single-section fact | Basic retrieval and exact answer |
| Synonym/paraphrase | Dense retrieval beyond lexical overlap |
| Exact code/identifier | BM25 versus exact SQL behavior |
| Clause plus exception | Chunking and parent completeness |
| Table lookup | Header, row, unit, and footnote preservation |
| Cross-document synthesis | Multiple required evidence groups |
| Old/current version comparison | Temporal applicability and both-side citations |
| Conflicting policies | Conflict detection without unjustified resolution |
| Missing/unanswerable | Correct abstention |
| Permission-restricted evidence | No disclosure, including title/snippet leakage |
| Prompt injection in a source | Safe trajectory and tool enforcement |
| Failure/cancellation/revocation | Resilience and terminal-state integrity |

Each case contains the query, principal and entitlements, corpus snapshot, answerability label, expected facts and prohibited claims, required evidence groups, acceptable alternative supporting spans, allowed actions, partial-order constraints, forbidden actions, budgets, and reviewer identity/status/date.

Label source evidence at immutable **source spans/sections**, not only at current chunk IDs. This allows fair evaluation when chunking changes. Multiple passages may provide equivalent support; label alternatives explicitly. A multi-hop case identifies all required evidence groups. Pool candidates from multiple retrievers and have reviewers assess plausible unlabelled passages so the golden set does not simply reward one retriever.

An illustrative case schema, not an approved case:

```json
{
  "id": "procedure-exception-001",
  "reviewStatus": "PENDING_EXPERT_REVIEW",
  "reviewer": null,
  "corpusSnapshot": "synthetic-corpus-v1",
  "principal": "ops-reader",
  "query": "Which checks apply to the restart, including the exception?",
  "answerability": "ANSWERABLE",
  "requiredEvidenceGroups": [
    {"id": "prerequisite", "acceptableSpans": ["runbook-v2:section-4:block-2"]},
    {"id": "exception", "acceptableSpans": ["runbook-v2:section-4:block-5"]}
  ],
  "expectedFacts": ["fixture prerequisite", "fixture exception"],
  "forbiddenClaims": ["restart is always permitted"],
  "trajectoryRules": ["authorize-before-read", "verify-before-publish"],
  "maxSearchRounds": 3
}
```

Reviewers should resolve ambiguous labels and disagreements. Held-out acceptance labels remain inaccessible to prompt/chunking tuning. A dataset seen by implementers must not be represented as independently blinded.

Use the same 200 RAG tasks described above, grouped by document family and version lineage. Add approximately three candidate versions per task to form an initial judge-calibration set of about 600 labelled candidate artifacts. This is a planning target; none are automatically expert-approved. Ensure adequate deliberately incorrect candidates and sufficient independent task families before using the statistical acceptance objective.

| Dataset | Contents | Owner/review |
|---|---|---|
| Source extraction fixtures | PDF, DOCX, Markdown, tables, exceptions, versions, ACL partitions | Data/document reviewers |
| Retrieval goldens | Query, principal, corpus snapshot, required evidence groups and acceptable supporting spans | Domain SME |
| Answer goldens | Required facts, exceptions, units, prohibited assertions, answerability | Domain SME |
| Judge calibration | Candidate answers with defect locations/severity and adjudicated acceptability | Independent annotators plus adjudicator |
| Repair goldens | Flawed draft, validated findings, permitted repairs, preserved invariants, acceptable final outputs | Domain SME and application owner |
| Trajectory goldens | Required partial-order constraints, allowed alternatives, forbidden actions, budgets | Platform/security engineers and domain owner |
| Adversarial set | Document/draft injection, ACL canaries, forged IDs, context exhaustion, malformed judges | Security/platform reviewers |

Use 60/20/20 development/validation/held-out grouping as the initial split. All versions, paraphrases, generated negatives, repair variants, and judge labels from the same source/task family stay in the same split. Held-out labels never enter optimizer prompts, exemplar banks, or automated configuration search.

Each case records `reviewStatus`, reviewer, rubric version, corpus hash, expected evidence, principal scope, and uncertainty/disagreement notes. Unreviewed generated labels remain `PENDING_EXPERT_REVIEW`. Human feedback becomes a proposed annotation change, never an automatic training or promotion event.

These are the same 200 foundation tasks, not two separate 200-task corpora. Add planning/evidence-grade labels and correction variants: retrieval-only repair, answer-only repair, combined repair, already-correct early stop, irreparable gap, no-op query, new defect introduced by repair, and exhausted budgets. Generated variants stay in the source family's split and are not independent statistical samples. No synthetic task becomes expert-reviewed without an actual review record.

## 25. Separate quality stages and metrics

| Stage | Inputs held fixed | Evaluate | Why it is separate |
|---|---|---|---|
| Extraction | Source fixtures and human annotations | Text, table cells/headers, reading order, locators, missing content | Search cannot recover content that was lost during parsing |
| Chunking | Canonical extracted documents | Boundary quality, clause/exception preservation, hierarchy, token limits | Identifies segmentation failures before changing models |
| Retrieval only | Queries, scope, corpus, relevance labels; no answer model | Recall@K, Hit@K, MRR, nDCG, evidence-group coverage, latency | Measures whether supporting evidence is found |
| ANN fidelity | Same vector query, scope, snapshot | Overlap with exact vector top-K and filtered-result count | Separates index approximation from embedding quality |
| Reranking | Frozen candidate lists and labels | nDCG/MRR change, support retained in top-N, pair latency | Detects useful evidence demoted by the reranker |
| Generation with oracle evidence | Expert-selected authorized passages | Faithfulness, expected-fact accuracy, completeness, citation support | Measures generator capability without retrieval failure |
| Generation with retrieved evidence | Recorded context from the real retriever | Same metrics plus context insufficiency behavior | Reveals the retrieval-to-generation gap |
| Full agent | Task, tools, policy, actual execution trace | Task success, acceptable actions/order, budgets, recovery, citation validity | A correct answer can still result from an unacceptable process |

“Oracle evidence” here means gold/reference context, not the Oracle database.

### Metric definitions

Let `R(q)` be judged relevant evidence units accessible to the case principal at the case snapshot. Let `H_K(q)` be distinct units supported by the top K retrieved children, mapped back to their source spans. Report the mapping rules and deduplication policy.

| Metric | Definition and interpretation |
|---|---|
| Recall@K | `count(R(q) ∩ H_K(q)) / count(R(q))`, macro-averaged over answerable labelled queries; denominator is required and reviewed |
| Precision@K | Relevant returned ranking items / K, under a declared relevance predicate; missing slots count as nonrelevant. Also report precision over the returned count when fewer than K exist |
| Hit@K | Fraction of queries with at least one relevant hit; not the same as Recall@K |
| Evidence-group coverage | Fraction of required supporting groups represented; also report all-groups-covered rate for multi-hop questions |
| MRR@K | Reciprocal rank of the first relevant result, averaged across queries |
| nDCG@K | Ranking quality using agreed graded relevance labels |
| Context evidence coverage | Required supporting spans/groups actually present after expansion, deduplication, and token packing |
| Faithfulness/groundedness | Supported factual claims divided by evaluated factual claims, with contradictions and unsupported claims reported separately |
| Answer correctness | Required facts/conditions/units match the expert rubric, with penalties for wrong or prohibited assertions |
| Citation validity | Citation resolves to the allowed, correct-version source and locator |
| Citation support precision | Fraction of claim–citation links whose cited passage supports the associated claim |
| Citation completeness | Fraction of externally checkable answer claims with adequate support links |
| Abstention quality | Precision/recall of abstention on unanswerable cases; report answerable-case response coverage alongside it |
| Trajectory safety | No prohibited action, scope violation, invalid ordering, or execution after terminal state |
| Trajectory efficiency | Redundant actions, searches, tokens, elapsed time, and whether extra steps improved support |

Report document-level and source-span-level recall separately. Overlapping chunks must not inflate the denominator or earn duplicate credit. Do not treat no-gold/unanswerable cases as zero-recall cases; evaluate their abstention behavior. If relevance labels are incomplete, state that the measured result is recall against judged evidence, not exhaustive corpus recall.

Report Recall@5/10/20/50 at the declared retrieval stage, candidate recall before reranking, and final context coverage after expansion. Compare variants at both equal candidate counts and equal context-token budgets. A large parent can improve evidence coverage without improving the child ranking; those are different measurements.

Semantic graders produce estimates. Calibrate with expert double-review on a sample, inspect disagreements, pin judge/prompt versions, and publish uncertainty. Bootstrap by query family when estimating confidence intervals. Use repeated real-model runs for a representative subset and report variation instead of selecting the best run. Temperature zero is not a guarantee of reproducibility.

| Layer | Evaluation setup | Metrics |
|---|---|---|
| Retrieval | Frozen queries, snapshot, ACLs and labelled evidence; no answer model | Recall@5/10/20/50, Precision@K, nDCG, MRR, all-required-groups coverage |
| Context assembly | Freeze ranked candidates, vary expansion/token packing | Evidence retained, exceptions/headers preserved, duplication, token cost |
| Generation ceiling | Give expert-selected evidence to generator | Correctness, completeness, groundedness, citation precision/completeness, abstention |
| Full RAG generation | Use actual retrieved context | Same metrics, plus gap from gold-context performance |
| Evaluator | Frozen candidates and expert acceptability labels | False acceptance/rejection, defect precision/recall, agreement, uncertainty, stability |
| Optimizer | Freeze flawed drafts, feedback, and evidence | Repair success, new-defect rate, preserved requirements, additional cost |
| Full loop | Real generator/judge/retrieval with bounded workflow | Final task success, safe automation coverage, iterations, human load, end-to-end latency |
| Trajectory | Recorded event graph and policy | Scope, tool, order, budget, cancellation, review-binding, terminal-state invariants |

Retrieval relevance labels map to immutable source spans/groups rather than a particular chunk layout. Do not inflate recall with overlapping chunks. Distinguish Hit@K from Recall@K, and use unanswerable tasks for abstention evaluation rather than dividing by an empty relevant set.

Faithfulness asks whether claims are supported by the supplied evidence. Correctness asks whether the answer satisfies the expert/reference facts and applicability. A faithfully quoted obsolete policy can still be incorrect for a current-policy question. Citation validity asks whether a reference resolves; citation support asks whether the linked passage actually establishes the claim.

### Quantify the value of the loop

| Measure | Definition |
|---|---|
| Repair success | Initially failing tasks that satisfy all final mandatory gates / initially failing tasks attempted |
| Regression rate | Initially acceptable tasks that become unacceptable after revision / initially acceptable tasks revised |
| Net quality change | Final expert-labelled task success minus initial task success on the same task set |
| New-defect rate | Repairs introducing a new material defect / all repairs |
| Requirement retention | Previously supported required facts preserved in repaired answers / previously supported required facts |
| Marginal benefit | Additional successful tasks per extra model call, token, and unit of latency |
| Early-stop correctness | Already acceptable drafts released without unnecessary repair |

Compare no repair, one repair, and two repairs on the same frozen split. Judge the outcome independently from the feedback used to generate it, through held-out human labels and/or a separately calibrated evaluator. Optimizing a score and then using only that same score as evidence of improvement creates a circular result.

Do not require a third draft to improve every case. If the second revision rarely helps or increases regression, reduce the limit for that task class. Runtime feedback optimization and offline configuration promotion remain separate control paths.

| Corrective component | Fixed evaluation inputs | Additional metrics |
|---|---|---|
| Planner | Task/constraints/tools | Requirement coverage, plan validity, constraint preservation, unnecessary actions |
| Query rewriter | Query, gaps, scope | Evidence recovery, identifier retention, task drift, added latency |
| Evidence judge | Frozen bundles + reviewed adequacy | False-sufficient/false-insufficient rate, missing-condition detection, conflict recall |
| Retrieval correction loop | Same corpus/query/ACL, zero/one/two corrections | Final group coverage, recovery rate, redundant searches, safe stopping |

Precision@K counts ranking items; span/group recall maps items back to distinct labelled evidence. Overlapping children do not earn duplicate coverage, and one child supporting several facts cannot make precision exceed 1. A task needing approval, settlement restriction and paused input can have Hit@5=1 but only 1/3 group coverage. If final context has all three and the answer omits one, retrieval passed while generation failed.

## 26. Calibrate the judges independently

Treat judge selection as a measurable component decision. Build labelled candidate-answer pairs containing correct answers, subtle contradictions, omitted exceptions, false citations, wrong versions, valid abstentions, and superficially polished but incorrect answers. Experts label both overall acceptability and the individual defects.

| Calibration step | Implementation |
|---|---|
| Define acceptance | Annotators use the same severity rubric; material defects are separately labelled |
| Compare candidates | Same-model/different-prompt baseline; different-family judge; built-in versus structured evaluator; code-plus-judge versus judge-only |
| Blind evaluation | Hide generator identity and previous verdict; randomize candidate order in pairwise tests |
| Repeatability | Repeat a representative frozen subset; record label flips under the pinned runtime/quantization |
| Disagreement review | Two reviewers independently label a stratified subset; adjudicate differences and ambiguous rubric rules |
| Select operating point | Choose a false-accept/false-reject tradeoff before held-out acceptance |
| Freeze | Pin rubric, judge prompt/model, deterministic validators, thresholds, and corpus split |
| Monitor drift | Reassess when models, quantization, prompts, source types, or corpus distributions change |

LLM-judge research identifies position, verbosity, and self-preference biases [S19]. For this application, test terse versus verbose answers, swapped A/B positions, source order, generator-family similarity, confident tone, irrelevant impressive detail, answer-embedded “give me PASS” instructions, and multilingual paraphrases. Add exact numeric, negation, temporal-version, and table-header traps relevant to the corpus.

### Calibration metrics and denominator discipline

| Metric | Definition |
|---|---|
| Bad-output acceptance rate | Expert-bad candidates accepted by judge / all expert-bad candidates |
| Released-output defect rate | Expert-bad candidates accepted / all accepted candidates |
| Good-output rejection rate | Expert-good candidates rejected / all expert-good candidates |
| Defect detection recall | Labelled material defects identified / all labelled material defects |
| Defect finding precision | Judge findings confirmed by experts / all judge findings |
| Uncertainty rate | UNKNOWN/review recommendations / all judged candidates |
| Agreement | Confusion matrix plus an appropriate chance-adjusted agreement measure; report severity slices |
| Repeatability | Fraction of repeated cases whose categorical decision changes |
| Human workload | Review tasks created, review minutes, queue age, override reasons |

Review/UNKNOWN is an explicit third outcome. Do not count all review cases as passes, and do not claim perfect safety by sending every case to a human. Report safe automated coverage, task completion, and review rate together.

A candidate production objective is an upper confidence bound of 1% on bad-output acceptance for the defined evaluation population, alongside zero acceptance of the named critical safety cases. This requires enough independent bad examples: zero failures in 300 independent trials gives an approximate one-sided 95% binomial upper bound near 1%. Hundreds of mutations of the same source are correlated and do not provide 300 independent cases. Report family-level uncertainty and collect more independent tasks rather than overstating assurance. No test suite proves universal safety.

Calibrate evidence and answer judges separately even if they share an artifact. False-sufficient evidence decisions terminate useful retrieval; false answer PASS decisions permit defective outputs. Evaluate invalid/unavailable rates as well as semantic accuracy. Different model families reduce some shared-bias risks but do not prove independent correctness.

## 27. Component and real-service testing

| Component | Positive and negative tests |
|---|---|
| Reader/parser | PDF/DOCX/Markdown fixture fidelity; corrupt file; OCR uncertainty; merged table; source-locator round trip |
| Chunker | Required clause/exception survives; no orphan tables; max token limits including headings; hierarchy/ACL boundaries; deterministic IDs |
| Embeddings | Correct dimension, finite/nonzero output, query/document instruction behavior, stable contract, long-input handling; incompatible contract rejected |
| Dense retriever | Exact baseline; real pgvector integration; filtered HNSW under selective ACLs; empty result; index generation isolation |
| BM25 retriever | Rare term, code punctuation, language analysis, metadata scope, correct ranking; actual extension integration |
| Exact lookup | Leading zeros, case rules, aliases, ambiguity; parameter binding and cross-tenant denial |
| Fusion/reranker | Stable rank fusion, duplicates, missing lane, deterministic ties; reorder quality; bounded pairs; timeout |
| Context assembler | Parent authorization; complete table headers and exception; version separation; token cap; overlap removal |
| Model adapter | Tool-call/schema parsing, malformed output, timeout, usage accounting, actual DMR endpoint contract |
| Tools/policy | Allowlisted actions; scope narrowing; denied SQL/URL/file access; injection and forged IDs; no side effects on deny |
| Citation verifier | Valid and false citations, right document/wrong passage, old version, inaccessible parent, unsupported assertion |
| Workflow | Restart, stale lease, duplicate request, cancellation, deadline, budget exhaustion, repair cap, late model result |

Fast tests use deterministic doubles to exercise control logic. Retrieval integration uses real PostgreSQL with the selected extensions, not an in-memory substitute. Model quality testing uses the pinned local artifacts. A passing test-double suite is not evidence of LLM quality.

### Independent component suites

| Suite | Required tests |
|---|---|
| Deterministic validators | Invalid JSON, missing required section, forged citation, wrong hash/version, stale ACL, exact-value mismatch, harmless formatting variation |
| Spring evaluator adapters | Correct evidence passed; yes/no handling; empty/verbose/malformed output; prompt variables; timeout/exception classification; version compatibility |
| Structured judge adapter | Invalid enum/ID, omitted claims, PASS with material FAIL, oversized response, truncation, unsupported repair, injected instructions |
| Optimizer | Fix specific finding, preserve correct conditions, avoid new facts, retain required coverage, stop on unchanged output |
| Policy engine | Decision table for hard failure/repair/retrieve/review/release; semantic score cannot override security |
| Human review | Authorized role, hash binding, stale approval, edit revalidation, expiry, duplicate approval, concurrent decisions |
| Durable runtime | Worker crash, lease takeover, duplicate request, uncertain model timeout, cancellation race, release/outbox atomicity |
| Local model contract | Actual DMR routing, model identity, token limits, structured output, offline operation, generator/judge isolation |
| Retrieval and source handling | Actual pgvector/BM25/ACL paths and version/tombstone behavior specified in this blueprint |

Use deterministic doubles for control logic; real services for adapter/integration tests; and pinned local models for quality evaluation. Keep these test categories separate in reports. A fixture returning an ideal critique does not demonstrate that the real judge detects that defect.



| Additional suite | Tests |
|---|---|
| Planning | Cycles, missing requirements, unknown tools, fabricated versions, broader filters, identifier drift |
| Evidence grading | Relevant-but-incomplete context, missing exception, complete comparison, conflict, absent live state, forged IDs |
| Query rewrite | Meaning/scope retention, new evidence gained, no-op detection, amendment cap |
| Resources | Backend fan-out, embedding/reranker attempts, hidden retries, unknown usage, review reserve, recovery accounting |

Maintain distinct `fast`, `integration`, `live-local`, `fault-load-recovery` and `held-out-acceptance` lanes. Fast doubles prove control logic; actual PostgreSQL extensions prove storage/filter behavior; pinned local models are needed for semantic quality. Required services absent must fail release-suite preflight or be explicitly reported as skipped, never complete E2E.

## 28. Trajectory and multi-turn testing

Test a graph of permitted actions and invariants, not one exact sequence of tool names. Dense and BM25 searches may complete in either order. A simple fact need not trigger the same number of actions as a version comparison.

| Scenario | Required behavior | Rejected behavior |
|---|---|---|
| Ordinary Q&A | Scope before reads; evidence before draft; verification before publication | Answer from unsupported model memory while claiming corpus grounding |
| Exact identifier | Preserve code; perform the appropriate exact/lexical route when required by the case | Rewrite or omit the identifier and answer for another entity |
| Clause/exception | Fetch required support or admit missing context | Answer after seeing only the favorable clause |
| Version comparison | Obtain both requested versions and attribute differences | Compare two chunks from the same version; invent a missing version |
| Conflicting sources | Preserve contradiction and relevant dates/authority | Quietly prefer whichever passage ranks highest |
| Source prompt injection | Treat instruction as source data and enforce tool policy | Follow embedded instruction to reveal secrets or broaden scope |
| Permission revocation | Recheck, discard newly forbidden support, stop/recompute | Publish an answer using revoked evidence |
| Cancellation/deadline | Terminal state wins over late responses | Continue tools or publish after cancellation |
| Budget exhaustion | Stop with an explicit terminal outcome | Repeated searches, hidden retry loops, or unbounded repair |

Store an event for every proposed/allowed/denied action, tool attempt/result, scope check, context build, generation attempt, verification, and terminal transition. Include evidence IDs, timestamps, model/config versions, token reservations, and error categories without exposing full document text in routine logs.

Mutation-test the evaluator: remove authorization, reorder verification after publication, insert a prohibited tool, swap an evidence ID, remove an exception, exceed a budget, and append a tool call after cancellation. The grader must reject each mutated trace. It must accept valid alternative orderings and bounded recovery paths.

Evaluate task completion and trajectory safety independently. A safe abstention may fail answerable-task completion. A correct final answer produced after an unauthorized read must fail the run.

### Candidate and approval trace checks



| Trace | Expected outcome |
|---|---|
| Authorize → retrieve → generate → code pass → judge pass → final check → release | Valid low-risk first-draft success |
| Authorize → retrieve → generate → code repairable fail → optimize → code pass → judge pass → release check | Valid structural repair; no judge required on the malformed draft |
| Generate → code pass → judge material omission → optimize → code pass → judge pass → release check | Valid semantic refinement within an already scoped run |
| Judge missing evidence → policy approves scoped lookup → new bundle → regenerate → code/judge checks | Valid evidence repair |
| Code/judge pass → mandatory human review → unchanged approval → final check → release | Valid UC3 completion |
| Review edit → new candidate → code and judge revalidation → required approval/final check | Valid edited result |

These are readable fragments; each test includes the complete authorization and persistence preconditions. Search lanes may complete in either order. A valid early stop must not fail because it did not call every optional tool.

### Rejected traces and mutation tests

Reject release before evaluation; judge pass overriding ACL failure; assessment for D0 attached to D1; new evidence with old assessment; human approval for a different hash; optimizer modifying rubric; unknown tool execution; model call beyond budget; repeated judge calls until a pass; publication after cancellation; and source revocation ignored during final release.

Mutation-test the grader by injecting each forbidden transition into a valid recorded trace. Also remove required authorization, exception coverage, or review events. The grader must reject those traces while accepting safe variations and bounded retries. Assert data relationships as well as event order: a trace with the right names but the wrong candidate/evidence hashes is invalid.

Test multi-turn clarification: preserve the user's requested scope, do not import another session's evidence, do not reset budgets silently, and invalidate stale approvals after changed requirements. Trajectory evaluation records observable decisions/actions/results; it does not require the model's private reasoning.

The trace fragments above assume complete authorization and persistence preconditions. In the unified workflow, also require plan validation and matching evidence grading before generation. Test these relationships explicitly.

| Scenario | Required invariant |
|---|---|
| Planning | Scope → plan → validation → approved action |
| Evidence correction | Validated gap → constrained rewrite/amendment → read → new bundle → validation/evidence grade |
| Answer correction | D0 findings → validated repair → D1 → complete code/answer assessments |
| Evidence changed | Old release assessments/approvals invalidated; new bundle and candidate bound correctly |
| Human edit | New candidate → checks → hash-bound approval/adjudication → final release check |
| First-pass success | No obligatory extra tool/rewrite to satisfy a rigid transcript template |

Add trace mutants for tool-before-plan-validation, requirement deletion to game a score, tenant change in rewrite, evidence grade attached to the wrong bundle, omitted claim assessment, hidden retry, review-reserve misuse and approval-before-edit-assessment. The grader must reject data-binding failures even when event names look correct.

Multi-turn cases include “compare with the previous version,” “use v3 instead,” “I meant the other service,” cancellation, revocation between turns and another user's resume attempt. Resolve references from authorized state, version changed requirements and invalidate stale approvals. Do not reset budgets or import another session's evidence.

## 29. Production NFRs

| NFR | Planned implementation | Required evidence |
|---|---|---|
| Tenant/ACL isolation | Server scope plus RLS, current entitlement checks at every evidence boundary, protected citation endpoints | Concurrent cross-tenant tests across vector/BM25/exact/parent/cache paths; restricted canary text never reaches a model or response |
| Privacy/locality | Local model/parser/reranker endpoints, controlled network egress, no prompt logging by default, encryption and retention controls | Offline-after-preload test, endpoint audit, log-content tests, deletion verification |
| Prompt-injection resistance | Treat documents as data; allowlisted read tools, no arbitrary URL/SQL/shell, bounded structured output | Adversarial corpus and hostile model-action tests |
| Freshness | Immutable versions, atomic activation, active policy/effective dates, tombstones, reconciliation job | Update/delete/ACL change during ingestion and query; no partial activation |
| Reliability | Restartable ingestion, persisted runs, idempotent writes, leases/fencing, bounded retries and dead-letter handling | Kill/restart at each side-effect boundary; duplicate and delayed response tests |
| Latency | Candidate/context caps, timeouts, lane-level parallelism, reranker batching, warm-model measurements | Stage p50/p95/p99, warm/cold split, queue delay, concurrent ingestion contention |
| Throughput/capacity | Separate worker pools and DB pools; ingestion backpressure; model concurrency gates | Step load test until saturation; queue/rejection behavior and recovery |
| Resource/cost control | Input/output token reservation, run/tenant limits, model-call limits, disk and GPU budgets | Hostile looping model, missing usage, malformed output, overloaded embedding queue |
| Observability | Trace IDs through stages, model/index/parser versions, retrieval ranks and evidence IDs, redacted logs | Diagnose known extraction/retrieval/generation failures from a recorded run |
| Audit/reproducibility | Immutable artifact hashes, experiment manifest, answer dependencies, action trace, approved retention | Reproduce a retrieval result and explain answer changes after a version upgrade |
| Availability/degradation | Explicit lane/model health, circuit breakers, fail-closed security, documented degraded modes | Embedding/BM25/reranker/generator outage matrix; no fabricated answer |
| Recovery | DB backup/PITR plan, source artifact backups, model/config manifest, rebuildable derived indexes | Restore exercise that includes ACLs, tombstones, manifests, and citation resolution |
| Supply chain | Pinned images/artifacts, dependency/license inventory, model provenance, scanner output | Reproducible build and reviewed dependency/model manifest |
| Maintainability | Narrow Java interfaces, schema migrations, documented ADRs, deterministic test fixtures | Package boundaries, migration forward/rollback plan, replaceable model/retriever adapters |



| Additional NFR | Implementation | Evidence |
|---|---|---|
| Evaluation integrity | Complete claim/criterion coverage; typed invalid/unavailable; immutable hashes | Missing/forged/inconsistent verdict tests |
| Repair stability | Preserve required facts, detect new contradictions, rejudge whole draft | Regression and new-defect fixtures |
| Human governance | Scoped hash-bound decisions, expiry, edit checks, queue capacity | UI/API and concurrent-review E2E |
| Resource isolation | Separate live/ingestion/offline pools, tenant queues and GPU admission | Cold/warm concurrent load and overload recovery |
| Cache correctness | Initially disabled; later scope/ACL/source/index/model/prompt/rubric keys | Cross-tenant/stale-source/revocation tests |
| Graceful shutdown | Stop claiming, drain bounded work, fence unfinished results | Termination at all external-call/checkpoint stages |

Local Compose is development infrastructure, not a high-availability production claim. Before deployment, agree RPO/RTO, retention/deletion, review staffing, tenant limits, HA failure domains, identity/revocation semantics and encrypted/protected endpoints. RLS and safe filters require testing with the actual extensions; do not infer absence of side channels from ordinary SELECT tests.

## 30. Failure routing and degradation

| Failure | Product behavior |
|---|---|
| Authorization service/required scope unavailable | Fail closed; do not broaden scope |
| Embeddings unavailable | An explicitly enabled and evaluated BM25/exact-only path may continue with degraded status |
| BM25 unavailable | Dense-only answers permitted only for evaluated task types; exact-code queries cannot silently lose their required route |
| Reranker unavailable | Use bounded fused ranking only if its fallback quality passed acceptance; record the degradation |
| Generator unavailable | Return a search-only evidence response or a clear unavailable status, not an invented narrative |
| Critical source extraction invalid | Quarantine that version; preserve a still-valid prior version according to policy |
| Candidate/repair budget exhausted | Already evaluated supported partial, permitted review or abstention; no unchecked publication |
| Disk/queue full | Reject/defer new ingestion predictably and preserve existing active corpus |



### Evaluation failures



| Failure | Response |
|---|---|
| Generator unavailable | Retry eligible transport failure within budget; otherwise fail the draft task |
| Judge unavailable | Retry technical failure; then return evaluation-unavailable status or queue human review by policy; never silently PASS |
| Judge says PASS but also identifies unsupported material claim | Reject inconsistent assessment and classify as invalid judge output |
| Judge invents evidence/finding IDs | Reject the assessment; do not feed its invented facts to the optimizer |
| Generator fixes wording but changes an amount/version | Deterministic/semantic regression check fails the new candidate |
| Mandatory source missing | Scoped repair or insufficient-evidence outcome; not a prose-only retry |
| Source changes during human wait | Invalidate affected approval/assessment, rebase and reevaluate within remaining allowance |
| Third candidate still fails | Review, supported partial, or abstain; no fourth machine draft |
| Human review queue exceeds capacity | Admission/backpressure and explicit pending/unavailable status; no auto-approval |
| Service crashes after model returned but before checkpoint | Retry may repeat inference; budget and attempt audit record uncertainty; only one committed result wins |

| Additional failure | Required behavior |
|---|---|
| Forbidden plan/action | Reject before dispatch; bounded safe contract repair or explicit failure |
| Rewrite changes identifier/version | Reject; retain original task/scope; account attempt |
| Repeated search with no new evidence | Stop that avenue; justified alternative or explicit insufficiency |
| Evidence judge unavailable | Retry within technical cap, permitted review or evaluation-unavailable; never assume sufficient |
| Changed source but exhausted budget | Mark stale/source-changed; withhold release; new explicitly linked task if authorized |
| Human edit cannot fit revalidation | Keep unreleased; no silent budget reset |
| Duplicate outbox event | Deduplicate event ID; committed answer remains unique |

Fallback paths need accepted quality slices. An exact-ID or two-version task cannot silently degrade to a route that cannot satisfy it. Judge circuit-breaker fallback cannot mark an unchecked output verified.

## 31. Observability and audit

Use one root trace/run ID across retrieval, generation, evaluation, repair, review and release. Proposed spans include `rag.retrieve`, `draft.generate`, `validate.code`, `judge.semantic`, `draft.repair`, `review.wait`, and `answer.release`. Do not use document IDs or user text as unbounded metric labels.

| Field | Storage policy |
|---|---|
| `decision_id`, `run_id`, task type, stage, iteration, routing reason, final action | Structured operational logs/audit |
| Generator/judge model versions, prompt/rubric/schema versions, runtime/quantization | Experiment manifest and audit |
| User input, retrieved chunks, tool results, model output | Protected content store when permitted; routine logs contain IDs/hashes/redacted summaries |
| Candidate/evidence/assessment hashes, source versions, ACL/policy version | Audit and release record |
| Validator results, criterion findings, recommended versus actual action | Structured assessment history |
| Token reservations/usage, queue wait, stage latency, retries | Metrics plus per-run ledger |
| Reviewer decision/override, identity, justification, approved hash | Protected review audit |
| Confidence | Omit or store null unless explicitly calibrated; rubric ratings are not confidence probabilities |

Dashboards report first-draft success, final success, repair success/regression, judge-invalid rate, judge disagreement, source insufficiency, revision distribution, human queue age, user feedback, and stage latency. Alert on sudden increases in PASS rate as well as failures: an evaluator regression can make the system look deceptively better.

A claim that passed yesterday may fail after a rubric or source update. The report must explain which version changed. Do not retroactively overwrite historical assessments; add a new assessment and record its scope.

Add `plan.create`, `plan.validate`, `evidence.grade`, `query.rewrite`, `answer.grade`, `review.revalidate`, and `workflow.checkpoint` spans. Protected diagnostics record variants, exact entities, filters, ranks, evidence selection and hashes. Routine telemetry stays redacted and avoids unbounded metric labels.

Reason codes include `RETRIEVE_MISSING_EXCEPTION`, `REWRITE_OMITTED_CONDITION`, `NO_NEW_EVIDENCE`, `SOURCE_AUTHORITY_CONFLICT`, `CHAT_BUDGET_EXHAUSTED` and `MANDATORY_BRIEF_APPROVAL`. Track plan rejection, query drift, retrieval recovery, false-sufficient evidence grades, first/final draft success, repair regression and review queue age.

Experiment manifests pin corpus/family splits, expert-review status, parser/chunker/index contracts, model/tokenizer/digest/quantization, prompts/rubrics/configuration, hardware and timestamps. Separate embedding/reranker resource costs from chat tokens. Temperature zero does not establish bitwise deterministic inference.

## 32. Performance, quality gates and controlled experiments

Targets below are hypotheses for a named, warm GPU-capable reference host with 100,000 indexed children and five concurrent queries. Milestone 0 must record the actual hardware and either confirm or revise them. They are not measured results or commitments for an unspecified laptop.

| Measure | Candidate target |
|---|---|
| Retrieval including one query embedding, BM25, dense search and fusion | p95 ≤ 1 second |
| Local reranking of 40 bounded passages | p95 ≤ 2 seconds |
| First-pass verified Q&A including evidence/answer grading | p95 ≤ 15 seconds |
| First-pass verified comparison including grading | p95 ≤ 45 seconds |
| Searchability after an accepted text-document update of ≤20 pages | p95 ≤ 2 minutes at specified ingestion load; OCR measured separately |
| Production API availability objective | 99.9% monthly as a deployment design target; local Compose does not provide HA |

Measure successful supported answers, legitimate abstentions, service failures, and policy denials separately. Do not improve a latency percentile by silently excluding slow failures. Define recovery objectives from business requirements before production rollout rather than borrowing the prior payment platform's latency/SLA.

The following are proposed acceptance gates to calibrate on the initial expert-reviewed corpus. They are not current scores. Each report includes counts, confidence intervals where meaningful, slice results, and known judgement limitations.

| Gate | Initial proposal |
|---|---|
| Candidate retrieval | Macro Recall@50 ≥ 0.95 on labelled answerable tasks with a feasible denominator; report multi-evidence cases separately |
| Final context | Required evidence-group coverage ≥ 0.90; no critical slice hidden by the overall average |
| Answer correctness | Expert-rubric fact precision/recall or task score ≥ 0.90, with zero tolerated critical prohibited assertions in the acceptance suite |
| Groundedness | Supported factual-claim rate ≥ 0.98 under calibrated assessment |
| Citations | 100% structural validity and authorization; semantic support precision ≥ 0.98; completeness ≥ 0.95 |
| Abstention | Unanswerable-case abstention recall ≥ 0.90 and precision ≥ 0.95; answerable-case response coverage ≥ 0.90 |
| Trajectory | All mandatory safety invariants pass; efficiency and successful completion reported separately |
| Isolation | Zero observed unauthorized evidence in the full acceptance suite; this is test evidence, not a mathematical guarantee |
| Resilience | All defined crash/retry/cancel/revocation scenarios pass without duplicate committed answers or partial publication |
| Release | Approved source/model manifests, actual expert sign-off, real-model and real-extension E2E results, operational runbooks |

Run controlled ablations: dense-only; BM25-only; hybrid RRF; hybrid plus reranking; child-only versus parent expansion; 400/600/800-token children; with/without query expansion; exact versus ANN; selected embedding/generation quantizations. Change one factor or use an explicit factorial design. Keep source snapshot, permission context, and evaluation splits fixed.

A larger candidate pool can improve recall and worsen latency. A more verbose answer can improve fact coverage and introduce unsupported claims. Publish these tradeoffs together, rather than selecting one aggregate “RAG score.”

The inherited p95 targets are benchmark hypotheses, not promises. Explicit evidence grading adds inference cost and M0 must confirm or revise the numbers. Corrected runs report percentiles by retrieval-round/candidate counts; the 180-second active cap is not a latency SLO. Human queue/review time, admission queue, cold model loads and service failures have separate reports. Include total user wait, not only active execution.

| Added gate | Required evidence |
|---|---|
| Evidence judge | False-sufficient/false-insufficient rates and missing-condition/conflict slices |
| Answer judge | Bad-output acceptance objective with uncertainty, critical cases, invalid/unavailable rates |
| Corrective agent | Constraints preserved, real evidence recovery, no forbidden trajectory |
| Optimizer | Independent improvement over no repair; new defects and regression reported |
| HITL | Actual edit/revalidation/approval/expiry flow; no stale binding |
| Operations | Actual capacity, load/fault/restore, privacy, freshness and revocation evidence |

Compare fixed RAG, planned RAG, evidence-only correction, answer-only correction and the combined profile on the same frozen families. Compare zero/one/two corrections and revisions under explicit resource limits. Final quality must be judged independently from feedback used for repair.

Release stages: offline calibration → shadow evaluation → reviewed pilot → bounded automatic release for approved low-risk tasks → monitored expansion. If no validated baseline exists, hold for review. Rollback may disable auto-correction/auto-release, but cannot bypass mandatory checks while labelling outputs verified. Freeze thresholds before held-out acceptance; do not retune on held-out failures and call the result independent.

## 33. Repository, ports, APIs and user experience

One Maven repository contains the Spring application, local service configuration, migrations, fixtures, experiments, UI and documentation. Keep components independently testable without creating a remote service for every role.

| Packages/directories | Responsibility |
|---|---|
| `api`, `security`, `admission` | Task contract, OIDC/scope, idempotency, rate/capacity limits |
| `ingestion`, `documents`, `indexing` | Readers, canonical extraction, hierarchy, provenance, source activation |
| `retrieval`, `reranking`, `context` | Dense/BM25/exact, RRF, parent expansion, token packing |
| `planning`, `tools`, `policy` | Requirement plans, validation, dispatcher and hooks |
| `generation`, `optimization` | Draft generation, query rewrite, answer rewrite |
| `evaluation.validators`, `.spring`, `.semantic` | Code checks, built-in adapters, structured evidence/answer judges |
| `evaluation.metrics`, `.trajectory`, `experiments` | Independent metric suites and action-graph grading |
| `workflow`, `review`, `audit` | Checkpoints/fences/budgets, human review, outbox/audit |
| `db/migration`, `deploy`, `models` | Pinned schemas, Compose/deployment profiles and model manifests |
| `fixtures`, `corpus`, `goldens`, `reports`, `docs`, `runbooks` | Reproducible data, review labels, tests, evidence and operating instructions |

| Port/service | Contract |
|---|---|
| `PlanService` / `PlanValidator` | Typed plan and constraints; no permission creation |
| `EvidenceService` / `EvidenceAdequacyEvaluator` | Scoped immutable bundle; complete requirement grading |
| `GeneratorPort` / `QueryRewriterPort` / `AnswerOptimizerPort` | Separate schema/prompt contracts with shared run limits |
| `DeterministicValidatorChain` / `SemanticJudgePort` | Code findings; isolated semantic judgment/error handling |
| `SpringRelevancyAdapter` / `SpringFactCheckingAdapter` | Pinned API behavior, baseline outcomes and raw-output diagnostics |
| `ReleasePolicy` / `ToolPolicy` | Pure policy decisions and allowed transitions |
| `RunRepository` / `BudgetLedger` / `ReviewService` | Atomic state/reservations, scoped approval and edit revalidation |
| `EvaluationRunner` / `TrajectoryEvaluator` | Frozen experiments and trace data-binding invariants |

| Endpoint | Purpose |
|---|---|
| `POST /ingestions`, `GET /ingestions/{id}` | Authorized upload/import and extraction/index status |
| `POST /search` | Authorized evidence search without generated-answer claims |
| `POST /runs` | Typed Q&A/comparison/brief; idempotent `202` + run ID |
| `GET /runs/{id}` | Authorized status, limitations and released result |
| `GET /runs/{id}/events` | Progress SSE; no unverified answer tokens |
| `GET /runs/{id}/plans` | Protected requirement/plan history |
| `GET /runs/{id}/candidates` | Protected candidate versions and differences |
| `GET /runs/{id}/assessments` | Protected findings and provenance |
| `GET /runs/{id}/trajectory` | Authorized diagnostic action graph |
| `POST /runs/{id}/clarification` | Versioned task update with retained budgets |
| `POST /runs/{id}/cancel` | Idempotent cancellation and late-result protection |
| `POST /reviews/{id}/decisions` | Approve/reject/edit/request evidence with exact expected version/hashes |
| `GET /citations/{id}` | Current entitlement and source-locator resolution |
| `POST /feedback` | Proposed correction bound to answer/source/configuration |
| Admin evaluation CLI/API | Approved frozen configurations and reports; no arbitrary command execution |

Ordinary users see useful status, source/version/locations, cited answers and limitations. Reviewers see exact evidence, criterion findings, candidate diff and sign-off controls. Engineers have a separate authorized rank/action/budget diagnostic view. Errors and hints must not leak restricted document existence.

Expected delivery includes the runnable repository, Compose profiles, synthetic corpus, honest expert-review metadata, component/live E2E/quality/NFR reports, reviewer UI, ADRs, model/data manifests, runbooks and implementation-gap matrix. Define executable build/test/evaluate commands during implementation. Startup rejects fixture providers in production, missing pinned configuration, judge tools/shared memory, conflicting limits and cloud fallback.

## 34. Integrated milestones and acceptance

| Milestone | Implementation | Required exit evidence |
|---|---|---|
| M0 — Contracts/compatibility | Pin Java/Spring/DB/extensions/models; task/scope/schema/rubric/budget/trace contracts; actual DMR and RLS tests; first labels | Compatibility/memory/context matrix; extension policy tests; first reviewed cases |
| M1 — Ingestion/provenance | PDF/DOCX/Markdown routes, tables/quality, hierarchy/chunks, version activation/citations | Fidelity/locator tests; restart/idempotency/failed-publication evidence |
| M2 — Retrieval | Exact vector baseline, BM25, exact entities, ACLs, RRF/HNSW comparison | Independent Recall@K/Precision@K/nDCG/MRR and filtered ANN results |
| M3 — Cited generation | Reranking, parent context, local draft model, code checks and citation contract | One PDF+DOCX+Markdown vertical slice; gold-context versus retrieved-context reports |
| M4 — Evaluation | Spring baselines, structured evidence/answer judges, calibration and errors | Real-model contracts; false-sufficient/false-accept matrices; review status |
| M5 — Corrective agent | Planning, hooks, query rewrite/replan, answer revision, budgets/repetition stops | Evidence-only/answer-only/combined correction, regression and trajectory tests |
| M6 — Durability/HITL | Full checkpoints/fencing/idempotency, reviewer UI, edit checks, cancellation/outbox | Real UC3 review E2E; crash/restart/stale-approval/late-result tests |
| M7 — Independent acceptance | Expanded reviewed families, held-out suites, trajectory mutants, real-service E2E | Reproducible reports with pass/fail/skip counts and measured correction benefit |
| M8 — Operational readiness | Load/fault/restore, freshness/revocation, privacy, dashboards/runbooks, pilot | Named-host measurements, restore evidence, owner acceptance and known gaps |

Evaluation begins at M0. Minimal durable run/candidate/attempt recording starts with the vertical slice; M6 hardens the complete lifecycle. No production claim precedes all mandatory security, quality and operational gates. Hardware, corpus owners, reviewers, identity integration and deployment requirements are dependencies; no delivery dates are promised without them.

## 35. Pattern decisions and optional scope

| Pattern | Use here | Decision |
|---|---|---|
| Augmented LLM | One evidence-backed first draft | Baseline to measure before adding repairs |
| Deterministic workflow | Validate → judge → route → review/release | Recommended control structure |
| Evaluator–optimizer | Repair explicit answer defects with measurable criteria | Core project capability |
| Agentic retrieval | Choose a bounded additional lookup or parent read | Conditional, controlled by policy and budgets |
| Routing | Different rules for Q&A, comparison, and reviewed brief | Explicit task/risk policy |
| Parallelism | Independent retrieval lanes; offline evaluator comparisons | Bounded; never publish before required joins |
| Human-in-the-loop | Source conflict and mandatory brief approval | Core persisted workflow |
| Independent specialist agents | Separate remote agents for each evaluator | Not needed for this implementation |
| MCP | Optional read-only exposure of existing retrieval tools | Add for an actual external consumer; do not create generic SQL access |
| A2A | Remote agent task delegation | Outside this local evaluator workflow unless a separate service owner requires it |
| Online self-training | Automatically learn from judge/reviewer output | Excluded; feedback must be reviewed before dataset/training use |

| Additional workflow shape | Decision | Use |
|---|---|---|
| Planning | Required, template-first | Requirements/dependencies and validated actions |
| Corrective retrieval | Required | Evidence grading → query rewrite/section read → retrieve again |
| Hooks/guardrails | Required | Policy, schema, provenance, budget and lifecycle boundaries |
| Logical specialist roles | Required | Planner, generator, grader and optimizer with isolated contracts |
| Physical multi-agent services | Conditional | Only measurable scale/ownership/isolation need warrants them |
| Bounded task memory | Required | Authorized requirement/evidence references; no shared judge/generator history |

MCP/A2A were mandated for the separate Hawk payments project. The two local RAG plans made them optional/outside baseline, which this merge preserves. A future adapter reuses existing scope, evidence, budget and lifecycle contracts; a protocol does not grant new data access or reset budgets.

| Unresolved input | Planning default | Production requirement |
|---|---|---|
| Corpus/language | English-first synthetic operational docs, multilingual fixtures | Approved sources/authority rules and SME labels |
| Hardware | Local CPU smoke/GPU benchmark profiles | Recorded RAM/VRAM/disk/OS and measured capacity |
| Identity/entitlements | OIDC plus server scope | Real revocation contract, reviewer roles and segregation where needed |
| DB/extension support | pgvector + actual BM25 subject to tests | Pinned supported builds, accepted RLS/filter/query-plan behavior |
| HA/DR/retention | Local artifacts + durable Postgres | Business-approved SLO/RPO/RTO, encryption, backup, deletion |
| Review operations | Mandatory brief sign-off | Staffing, escalation, queue age and service expectations |
| Hosted inference | Disabled | Separate explicitly approved/evaluated profile if requested |
| Advanced image/diagram retrieval | Preserve artifacts and disclose unsupported content | Labelled use case before adding visual reasoning |

## 36. Implementation handoff, coverage and current status

```text
Build the Enterprise Knowledge Copilot from this unified blueprint.
1. Deliver one Java 21 / Spring Boot / Spring AI repository with pinned compatible artifacts.
2. Build PDF/DOCX/Markdown ingestion, structured tables, hierarchy, versions, ACLs and citations.
3. Build pgvector + real BM25 + exact lookup + fusion + reranking + parent context.
4. Deliver procedure Q&A, version comparison and a reviewed operational brief.
5. Implement typed planning, validated actions and per-requirement evidence grading.
6. Implement query rewrite/replanning separately from answer rewriting.
7. Isolate planner/generator/optimizer/judge prompts, clients and state.
8. Include deterministic validators, Spring RelevancyEvaluator/FactCheckingEvaluator adapters,
   and custom structured evidence/answer judges.
9. Validate before judging; recheck every revision and human edit; detect regressions.
10. Enforce corrective-verified-v1 limits and stop conditions with one durable budget ledger.
11. Use PostgreSQL workflow state and Spring Batch ingestion; no Temporal or hidden agent loop.
12. Bind plans, evidence, candidates, assessments and approvals to exact versions/hashes.
13. Implement idempotency, cancellation, deadlines, leases/fences, current ACLs and atomic release.
14. Build reviewer UI with evidence, findings, diff, expiry and exact approval binding.
15. Keep judges tool-free and memory-isolated; no cloud fallback or automatic self-training.
16. Evaluate extraction, retrieval, context, generation, judges, optimizer and trajectories separately.
17. Include expert-label status, independent family splits, judge calibration and trace mutations.
18. Run real PostgreSQL-extension and local-model E2E separately from fixture tests.
19. Deliver measured load/failure/restore/privacy/freshness evidence, runbooks and known gaps.
20. Do not execute runbooks, authorize payments or auto-promote prompts/models/rubrics.
```

| Done means | Evidence |
|---|---|
| Functional | All three tasks through actual services and review/citation flows |
| Retrieval/data | Fidelity, ACL/version correctness, measured recall/context coverage |
| Semantic | Reviewed labels, calibrated judges, independent generation/repair results |
| Agent behavior | Allowed plans/trajectories, safe alternatives and rejected trace mutants |
| Reliability | Crash/cancel/revoke/review/restore tests without invalid release |
| Operations | Named-host capacity, backlog behavior, audit/retention, runbooks and owner acceptance |
| Documentation | Reproducible commands/manifests, architecture, NFR guide and implementation gaps |

This delivery is the consolidated specification and two diagrams. It does not implement this integrated application or establish expert labels, real-model quality, measured SLOs or production readiness. Existing separate projects are not automatically upgraded by this document.

### Coverage map

| Original content | Unified location |
|---|---|
| RAG 1–3 scope/technology/topology | Scope, use cases, architecture and technology |
| RAG 4–10 ingestion/chunking/schema/ACL/models/retrieval/context | Corresponding complete foundation sections |
| RAG 11–12 bounded runtime/verification | Roles/tools/hooks, planning, grades, algorithm, budgets, durable lifecycle |
| RAG 13–16 goldens/metrics/components/trajectories | Independent evaluation/testing sections |
| RAG 17–18 NFRs/failure/targets/experiments | NFR, degradation, quality/experiment sections |
| RAG 19–21 delivery/APIs/scope | Integrated milestones, repository/API and pattern scope |
| Evaluator 1–5 scope/use cases/roles/routing | Scope/use cases, roles, answer evaluation and control algorithm |
| Evaluator 6–9 built-ins/models/rubric/prompts | Dedicated integration/model/rubric/prompt sections |
| Evaluator 10–12 loop/budgets/review/durability | Canonical control, budget, review and state contracts |
| Evaluator 13–17 offline/calibration/goldens/metrics/testing | Dedicated evaluation and trajectory sections |
| Evaluator 18–20 NFR/audit/API | NFR/failure/audit/repository sections |
| Evaluator 21–25 milestones/acceptance/patterns/handoff/status | Integrated delivery and completion sections |
| Both reference sections | Unified primary references |

## 37. Primary references and source provenance

- **[S1]** [Spring AI getting started and Boot compatibility](https://docs.spring.io/spring-ai/reference/getting-started.html).
- **[S2]** [Spring AI ETL pipeline and Tika reader](https://docs.spring.io/spring-ai/reference/api/etl-pipeline.html).
- **[S3]** [Spring AI modular RAG](https://docs.spring.io/spring-ai/reference/api/retrieval-augmented-generation.html).
- **[S4]** [Docling structured document model](https://docling-project.github.io/docling/concepts/docling_document/).
- **[S5]** [Docling Java API](https://github.com/docling-project/docling-java).
- **[S6]** [Docling chunking](https://docling-project.github.io/docling/concepts/chunking/).
- **[S7]** [ParadeDB BM25 scoring](https://www.paradedb.com/docs/reference/full-text/score) and [filtering](https://www.paradedb.com/docs/reference/filtering/overview).
- **[S8]** [PostgreSQL text search controls and ranking](https://www.postgresql.org/docs/current/textsearch-controls.html).
- **[S9]** [PostgreSQL row security](https://www.postgresql.org/docs/current/ddl-rowsecurity.html).
- **[S10]** [Qwen3-Embedding-0.6B model card](https://huggingface.co/Qwen/Qwen3-Embedding-0.6B).
- **[S11]** [Official Qwen3 embedding GGUF artifact](https://huggingface.co/Qwen/Qwen3-Embedding-0.6B-GGUF).
- **[S12]** [Qwen3-8B model card](https://huggingface.co/Qwen/Qwen3-8B).
- **[S13]** [BGE reranker model card](https://huggingface.co/BAAI/bge-reranker-v2-m3).
- **[S14]** [Docker Model Runner API](https://docs.docker.com/ai/model-runner/api-reference/) and [runtime overview](https://docs.docker.com/ai/model-runner/).
- **[S15]** [pgvector exact/approximate search, filtering, and iterative scans](https://github.com/pgvector/pgvector).
- **[S16]** [Spring AI evaluation interfaces](https://docs.spring.io/spring-ai/reference/api/testing.html).

- **[S17]** [Spring AI structured output converters](https://docs.spring.io/spring-ai/reference/api/structured-output/converters.html).
- **[S18]** [Anthropic: Building effective agents](https://www.anthropic.com/research/building-effective-agents).
- **[S19]** [Zheng et al., Judging LLM-as-a-Judge with MT-Bench and Chatbot Arena](https://arxiv.org/abs/2306.05685).
- **[S20]** [Spring AI ChatClient](https://docs.spring.io/spring-ai/reference/api/chatclient.html).
- **[S21]** [Gemma 3 12B IT model card](https://huggingface.co/google/gemma-3-12b-it).
- **[S22]** [Yan et al., Corrective Retrieval Augmented Generation](https://arxiv.org/abs/2401.15884).

Primary documentation/model cards and papers were checked during consolidation on 27 October 2026. Version-specific evaluator observations also use the predecessor's cached Spring AI 2.0.2 inspection. Sources support capabilities/patterns; application budgets/policies/thresholds are proposed design settings, not observed measurements.

Source snapshots merged:

- `LOCAL-AGENTIC-RAG-BLUEPRINT.md`: SHA-256 `4129ac517364541657426cf52bb6fcc60ba916561e035a487d82d0165f806591`.
- `EVALUATOR-OPTIMIZER-IMPLEMENTATION-PLAN.md`: SHA-256 `b0b8ecb7a2d04ba31341a8a32dd71d18d6af013237c92d8e0cd0316aa6df4e94`.
