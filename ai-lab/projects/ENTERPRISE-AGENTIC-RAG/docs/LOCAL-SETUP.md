# Local and live setup

## 1. Deterministic application first

Use Java 21 and Maven 3.9+, then `mvn verify` and run the demo command in the README. The included binary PDF/DOCX examples need no Python document libraries to ingest. To regenerate the synthetic corpus install `python-docx` and `reportlab`, then run `python3 scripts/generate_corpus.py`. Regeneration produces new proposals; review hashes and labels before comparing experiments.

The demo is deliberately separate from live inference. H2 data lives under `data/`; use a new database path to isolate experiments. `WRITE_DELAY=0` is important for its hard-kill test. Never use H2 to claim extension, query-planner or production durability acceptance.

## 2. Prepare local model artifacts

Select three compatible roles: a JSON-capable instruction model for generation/planning, a **different model and artifact digest** for evidence/answer judging, and a 1,024-dimensional embedding model. The configuration examples use Qwen3 generation, Gemma3 judging and Qwen3 embeddings; they are candidates requiring hardware and quality validation, not a promise that every similarly named Docker artifact supports the contract.

| Contract | Required value/check |
|---|---|
| DMR endpoint | Host `http://localhost:12434/engines/v1`; container `http://model-runner.docker.internal:12434/engines/v1` |
| Chat | JSON object response format, ordinary non-tool responses, known finish reason, bounded output |
| Context | At least 12,500 tokens plus any provider/template safety margin; full input <=10,000 and judge output <=2,500 |
| Thinking mode | Disable extra thinking or include it in the tested tokenizer/context/output contract; the utility uses `enable_thinking=false` |
| Embedding | Exactly 1,024 finite, nonzero values; preserve query prefix, dimensions and artifact identity |
| Generator/judge tokenizers | Exact artifacts/chat templates corresponding to the served models; native tokenization, not characters/4 |
| Reranker | Local sequence-classification cross-encoder with one scalar per query/passage, e.g. validated BGE reranker artifact |
| Identity | Record actual DMR model inspect output and immutable artifact digests, not invented SHA256 strings |

DMR is the **inference server**. pgvector and BM25 run in PostgreSQL; pgvector does not run “inside DMR.”

Example Docker Desktop setup (check the installed DMR version's CLI options):

```bash
docker desktop enable model-runner --tcp 12434
docker model pull ai/qwen3
docker model pull ai/gemma3
docker model pull ai/qwen3-embedding
docker model configure --context-size 16384 ai/qwen3
docker model configure --context-size 16384 ai/gemma3
docker model inspect ai/qwen3
docker model inspect ai/gemma3
```

Do not expose port 12434 to untrusted networks. DMR's API is not authenticated. Hosted services are not substituted if local inference fails.

Prepare a directory containing `generator-tokenizer/`, `judge-tokenizer/`, `embedding-tokenizer/`, `reranker/`, and `docling/`. Download approved artifacts beforehand on a trusted connected machine; record model licenses, revisions, checksums and chat templates. Runtime Python services use local files only and `trust_remote_code=false`. The Docling adapter rejects partial extraction, images requiring manual interpretation, missing table headers and absent PDF provenance. This is conservative: picture-heavy documents need an explicit human-reviewed extraction workflow.

The supplied Python requirements pin direct package versions. The sidecars were syntax checked here, not built or run with model weights. Resolve and hash-lock the full transitive dependency graph, validate CPU/CUDA wheels, and exercise the parser against your source types before promotion.

## 3. PostgreSQL and application

```bash
cp .env.example .env
# Edit .env: unique passwords, model directory, actual model digests and OIDC issuer.
docker compose config
docker compose up --build
```

Compose provisions a local ParadeDB instance, Docling adapter, tokenizer/reranker service and Java app. DMR and OIDC are external to this Compose topology. The default database tag is for local discovery; pin `PARADEDB_IMAGE` to a verified `@sha256:...` digest for live tests and release. PostgreSQL initialization scripts run only on an empty data volume. Do not delete an existing volume to repair a migration problem.

The initialization creates extensions as the database administrator, then separates `copilot_owner`, `copilot_app` and `copilot_ingest`. Flyway uses the owner; normal queries use the app; index writes use ingestion. The live preflight rejects runtime ownership/BYPASSRLS/superuser privileges. Production should execute migrations in a separate deployment job and remove migration credentials from the runtime environment.

The Compose private network isolates database and parser/reranker services; the app also has a network path to DMR and OIDC. It is **not a complete egress-deny policy**. Add firewall/network-policy allowlists for your production environment. Add TLS termination, secret management, quotas, observability collectors, backup/PITR and availability configuration separately.

## 4. Identity and source access

JWTs require `iss` matching `OIDC_ISSUER`, audience `enterprise-copilot`, `sub`, `tenant`, and a top-level `roles` array. Roles are `ANALYST`, `REVIEWER`, `INGEST`, `APPROVER`, `ADMIN`. The app uses `sub` as principal identity, so ACL entries must contain the actual subject, not a display name.

A trusted administrator registers principals with `POST /admin/principals`. Source activation requires both `INGEST` and `APPROVER`; source readers must be registered. Add the administrator to a document's readers if they need to inspect or modify it. A reviewer also needs document access. The demo's names and passwords are not valid production identity configuration.

For the Python evaluator set `EVAL_ADMIN_TOKEN`, `EVAL_ANALYST_TOKEN`, `EVAL_REVIEWER_TOKEN` and `EVAL_RESTRICTED_TOKEN` as needed. The current sample source ACL list uses the demo subject names; adapt it to your test IdP subjects before live ingestion. Tokens are read from environment and are not written to reports.

## 5. Mandatory live verification

```bash
RUN_POSTGRES_TESTS=true PARADEDB_IMAGE='your-approved-image@sha256:actual-digest' mvn verify
RUN_LIVE_MODEL_TESTS=true mvn verify
```

For model tests export `DMR_URL`, `UTILITIES_URL`, the three model names and their digests. When running tests on the host, make the utility endpoint accessible only on loopback through a temporary approved override, or run tests in the same private network. A simple JSON smoke test does not establish semantic quality: run the oracle-context evaluator, calibration corpus, full retrieval/answer regression and adversarial suite afterward.

Primary references: [Spring AI testing](https://docs.spring.io/spring-ai/reference/api/testing.html), [DMR API](https://docs.docker.com/ai/model-runner/api-reference/), [DMR configuration](https://docs.docker.com/ai/model-runner/configuration/), [ParadeDB](https://docs.paradedb.com/), [pgvector](https://github.com/pgvector/pgvector), [Docling](https://docling-project.github.io/docling/). Recheck compatibility before changing pinned versions.
