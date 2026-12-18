# Delivered implementation and remaining acceptance

The code is a runnable, production-oriented reference implementation. It is not an approved production deployment. The original blueprint and diagrams describe the target design; use this matrix to distinguish delivered functionality from acceptance work.

| Capability | Delivered | Validation / remaining work |
|---|---|---|
| Java/Spring AI application and UI | Implemented | Built and exercised over HTTP; full browser/accessibility review pending |
| Three bounded use cases | Procedure Q&A, version comparison, readiness brief | Fixture flows tested; semantic model quality requires live evaluation |
| Ingestion | Real Spring Batch/JDBC, Markdown AST, simple Tika/POI/PDFBox demo, Docling live adapter | Binary fixture tests pass; live Docling/OCR/layout fidelity pending |
| Hierarchical chunking | Parents/children, provenance, table rows with repeated headers, atomic-block quarantine | Tested; semantic/LLM chunking is not implemented |
| Hybrid retrieval | pgvector, ParadeDB BM25, exact entities, RRF, reranking, parent expansion | Application contracts tested; real extension and full-schema Testcontainers lanes supplied but skipped here |
| DMR and local utilities | Actual Spring AI adapters, tokenizer/reranker/parser sidecars | HTTP SDK contract tested against a stub; actual weights/sidecars not run |
| Corrective agent | Bounded planning, evidence/query repair, generation, code checks, semantic grading, answer optimization | Combined query/answer repair, no-op stops, root budgets and fresh validation tested |
| Spring AI evaluators | RelevancyEvaluator and FactCheckingEvaluator offline adapters/runner | Adapter tests pass; live local judge calibration pending |
| Durable lifecycle | Checkpoints, fencing, idempotency, cancellation, budgets, waits, review, atomic release/outbox | Unit and hard-kill/restore HTTP tests pass with fixture inference |
| Human review | Distinct reviewer, immutable approval binding, edits revalidated | Tested; unresolved semantic REVIEW currently abstains rather than supporting an override |
| Golden dataset | 100 sources, 200 task proposals, 600 candidate proposals | 0 expert-reviewed; proposed held-out split is not genuinely blinded |
| Independent evaluation | Ranked retrieval, oracle-context generation, answer baseline, trajectory invariants/mutations | Fixture reports included; full live/expert quality acceptance pending |
| Security | OIDC, principal registry, source ACL/RLS, current reauthorization, protected artifacts | Application tests pass; target IdP/RLS/penetration review pending |
| Observability | Actuator/Micrometer, durable attempts/budgets/artifacts/trajectory/reviews | Complete production dashboards/alerts and immutable audit export pending |
| Recovery/load | Real process restart, offline H2 restore, 20-request concurrent search workload | PostgreSQL PITR/failover, sustained inference capacity and RPO/RTO unmeasured |
| Deployment | Dockerfiles, local Compose, CI, migration roles and runbooks | Compose/sidecar live build, image digests, dependency hash locks and security sign-off pending |
| Source synchronization/cache | Explicit immutable ingestion and epoch invalidation | No automatic source watcher/CDC or shared answer cache |
| Retention/governance | Documented requirements and protected feedback | No retention/erasure/legal-hold worker or outbound outbox dispatcher |
| MCP/A2A | Excluded from this RAG baseline | Requirements of the separate payments project; no interoperability implementation claimed |

Before production: run the live PostgreSQL/migration/RLS and DMR/tokenizer/reranker/Docling lanes; approve independent expert labels and calibrate judges; evaluate adversarial inputs and optimizer regressions; validate multi-instance quotas, failover/restore and sustained load; configure TLS, OIDC, secrets, scanning, retention, audit export and operating ownership. Ratify quality thresholds and SLOs from those results. Keep automatic live release disabled until the risk owners approve its calibration.
