# Enterprise Agentic RAG — unified implementation

A Java-first Enterprise Knowledge Copilot implementing the unified blueprint in [docs/BLUEPRINT.md](docs/BLUEPRINT.md). Spring AI supplies model integration; explicit Java policy and a persisted state machine control the agent lifecycle. Temporal is not required.

**Delivery status:** executable application, local UI, durable workflow, ingestion, retrieval adapters, evaluator–optimizer, evaluation harnesses and deterministic verification. This is a production-oriented reference implementation, **not a production acceptance certificate**. DMR, Docling, the real cross-encoder, PostgreSQL extensions and expert quality acceptance require the separate live validation lane. See [coverage and remaining gates](docs/IMPLEMENTATION-STATUS.md) and the measured [verification report](reports/VERIFICATION.md).

## Three bounded business use cases

| Use case | Example | Result and boundary |
|---|---|---|
| Procedure Q&A | “What approval, restrictions and prerequisites apply to ACH-INTAKE restart?” | Cited procedural guidance; always discloses unavailable live operational state. |
| Version comparison | “Compare ACH-INTAKE runbook v3 and v4.” | Retrieves both explicit versions, explains changes and team impact. |
| Operational readiness brief | “Draft the ACH-INTAKE change readiness brief.” | Scope, prerequisites, risks, rollback conditions and open questions; requires a distinct authorized reviewer. |

The supplied corpus is synthetic. These are knowledge-assistance workflows, not bank production procedures, payment decisioning, arbitrary SQL agents or autonomous operational execution. This project is separate from the earlier HWK payment platform.

## Run the deterministic demo

Prerequisites: Java 21 and Maven 3.9+. Python 3 is needed for the HTTP/evaluation scripts. The demo does not require Docker or downloaded models.

```bash
mvn -B verify
java -jar target/enterprise-agentic-rag-1.0.0.jar --spring.profiles.active=demo
```

Open **http://127.0.0.1:8080**. The UI provides Ask, Search, Review and Ingest views. Demo users are `admin`, `analyst`, `reviewer`, and `restricted`; password is `local-demo-only`. The profile binds to loopback and clearly labels responses `FIXTURE_NOT_LIVE_LLM`. Use `--copilot.demo-password=...` to change the local password. Never expose this profile publicly.

Seed and exercise the first source family against the running demo:

```bash
python3 scripts/evaluate.py --suite all --limit 10
```

This ingests Markdown, DOCX and PDF fixtures and writes `reports/evaluation.json`. Use the UI's `analyst` identity to ask questions; switch to `reviewer` to approve a brief. Ingest as `admin`, with readers `admin`, `analyst`, `reviewer`. The `restricted` user deliberately lacks document access.

Run the packaged app over real HTTP, including hard-kill/restart and restore checks:

```bash
python3 scripts/http_e2e.py
```

The script launches and stops its own Java process with an isolated file database. It does not touch the normal demo database.

## Live local-model deployment

Use [LOCAL-SETUP.md](docs/LOCAL-SETUP.md). The live path is:

| Component | Implementation |
|---|---|
| Application | Java 21, Spring Boot 4.0.9, Spring AI 2.0.2 |
| Workflow | JDBC checkpoints, leases/fencing, cumulative budgets, atomic release/outbox |
| Ingestion | Spring Batch; Markdown AST; local Docling service for PDF/DOCX; Spring AI Tika integration |
| Search | PostgreSQL + pgvector + ParadeDB `pg_search` BM25, exact identifiers, RRF |
| Ranking/context | Local cross-encoder; child ranking; bounded parent expansion; current ACL checks |
| Models | DMR OpenAI-compatible chat/embedding endpoints; different generator and judge identities |
| Evaluation | Code validators, complete-coverage structured judges, Spring `RelevancyEvaluator` and `FactCheckingEvaluator` offline baselines |
| Authentication | OIDC JWT issuer/audience/tenant/roles plus registered principals |

The Docker Compose definition is a **local integration topology**, with externally configured OIDC and DMR. It is not a hardened Kubernetes deployment. Model weights, tokenizer files and credentials are intentionally not bundled. The live application refuses missing model digest pins, unsafe database roles and missing search extensions.

## What is agentic here?

Planning is constrained by immutable task requirements and allowed tools. Retrieval fans out across independent search lanes. The agent grades available evidence, chooses query repair when information is missing, generates a structured candidate, runs code validators, requests semantic evaluation, and may rewrite an answer or retrieve again. Every repair is budgeted and every revised candidate is rechecked. No model directly executes tool calls or publishes an answer.

The loop is **planning → retrieve → validate/grade evidence → generate → deterministic checks → semantic grade → repair/recheck → review/release**. It can abstain, request input, reject or expire. It cannot keep retrying an unchanged failed judgment until it obtains a pass.

## Evaluation commands

| Evaluation lane | Command | What it measures |
|---|---|---|
| Components and policy | `mvn verify` | Parsing, citation checks, ACLs, contracts, budgets, lease/cancel/review semantics, trajectory mutations, Spring evaluators |
| Ranked retrieval | `python3 scripts/evaluate.py --suite retrieval --limit 10` | Fused/reranked child Recall@K, precision, MRR, nDCG; separate source-unit and context coverage |
| End-to-end answers | `python3 scripts/evaluate.py --suite generation --limit 10` | Outcome, deterministic fact coverage, prohibited claims and citations; does not invent semantic accuracy scores |
| Trajectories | `python3 scripts/evaluate.py --suite trajectory --limit 10` | Actual event-sequence invariants and candidate/evidence bindings |
| Generation isolation | Command below | Fixed oracle context; generation and judges evaluated without retrieval |
| Real extensions | `RUN_POSTGRES_TESTS=true PARADEDB_IMAGE=... mvn verify` | Real pgvector, BM25, RLS and transaction-context behavior; Docker required |
| Real models | `RUN_LIVE_MODEL_TESTS=true mvn verify` | DMR JSON output, embedding dimensions, tokenizer and reranker contracts; configured services required |

```bash
COPILOT_EVAL_MODE=fixture java \
  -Dloader.main=dev.copilot.OfflineEvaluatorMain \
  -cp target/enterprise-agentic-rag-1.0.0.jar \
  org.springframework.boot.loader.launch.PropertiesLauncher \
  eval/oracle-generation.jsonl reports/oracle-generation-fixture.json
```

Remove `COPILOT_EVAL_MODE=fixture` and supply the live model environment variables to run the independent generator/judge lane. In live mode it also invokes the actual Spring AI evaluators. These are model judgments, not expert ground truth. See [EVALUATION.md](docs/EVALUATION.md) for definitions and acceptance gates.

## Where to read and modify

| Area | Files |
|---|---|
| Architecture and trade-offs | [ARCHITECTURE.md](docs/ARCHITECTURE.md), [ENTERPRISE-AGENTIC-RAG-ARCHITECTURE.png](docs/ENTERPRISE-AGENTIC-RAG-ARCHITECTURE.png) |
| All NFRs, controls and limitations | [NFR-GUIDE.md](docs/NFR-GUIDE.md) |
| Setup and model contracts | [LOCAL-SETUP.md](docs/LOCAL-SETUP.md) |
| Evaluations and expert review | [EVALUATION.md](docs/EVALUATION.md) |
| Operational procedures | [RUNBOOKS.md](docs/RUNBOOKS.md) |
| API examples and errors | [API.md](docs/API.md) |
| Contracts and policy | `Types`, `Policy`, `Checks` |
| Ingestion and retrieval | `Readers`, `Chunker`, `Ingestion`, `Knowledge`, `Retrieval` |
| Runtime | `Runs`, `RunData`, `Workflow`, `Reviews`, `Release`, `Worker` |
| Models and evaluation | `LiveModels`, `ModelService`, `SpringBaselines`, `Evaluation`, `OfflineEvaluatorMain` |
| Data and security | `db/migration`, `db/postgresql`, `SecurityConfig`, `Access`, `RequestBoundary` |

Retain the distinction between implemented controls, fixture verification, live integration verification, expert quality acceptance and operational sign-off when extending this project.
