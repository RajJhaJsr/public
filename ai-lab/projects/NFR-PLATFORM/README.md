# Spring AI Business NFR Platform

Two business applications, one shared runtime, an authenticated MCP policy service and an evaluation module. The emphasis is **observable, bounded and recoverable execution**, with documentation that explains the implementation and its limits.

| Module | Responsibility |
|---|---|
| `platform-core` | Durable agent loop, Spring AI adapter, tool policies, auth, audit, budgets, outbox, context, retrieval and operations APIs. |
| `payment-app` | Investigation, fixed parallel evidence gathering, human approval and an idempotent simulated refund. |
| `review-app` | Document ingestion, specialist child agents, coverage reconciliation, report grading and bounded revision. |
| `policy-mcp` | Authenticated, read-only approved reference policies over stateless Streamable HTTP MCP. |
| `evaluation` | Cross-application HTTP/MCP tests, optional PostgreSQL verification and offline evaluation gates. |

**Start with [the NFR guide](docs/NFR-GUIDE.md)**, then [requirements coverage](docs/REQUIREMENTS-MATRIX.md). [Validation](docs/VALIDATION.md) records what was actually executed. This is a production-oriented reference implementation; the local payment ledger and model fixtures are explicitly simulators. Production acceptance includes your real integrations, operational environment and measured quality/security gates.

## Build and test

Requirements: JDK 17 or newer, network access to Maven Central on the first build. The wrapper pins Maven 3.9.9. No Docker or model credentials are required for the default integration tests.

```bash
./mvnw clean verify
```

Windows: `mvnw.cmd clean verify`. Import the root `pom.xml` in IntelliJ. The test suite starts a Temporal test service and real HTTP application contexts, uses H2 for portable database tests, and makes a real authenticated SDK call to the MCP server. Live-model quality is a separate validation step.

## Run the local stack

Docker Compose and Python 3 are needed for this path:

```bash
python scripts/dev-env.py
./mvnw package
docker compose up --build -d
python scripts/demo.py
```

The script creates separate analyst/reviewer/service identities, investigates `P123`, approves a simulated refund, checks its audit chain, then reviews three supplier-contract sections. Re-running the same request demonstrates idempotency. `P124` remains a pending-payment scenario suitable for load testing. All published ports bind to localhost.

| Service | Local URL |
|---|---|
| Payment API | `http://localhost:8081` |
| Review API | `http://localhost:8082` |
| MCP endpoint | `http://localhost:8083/mcp` |
| Temporal development UI | `http://localhost:8233` |
| Optional observability UI | `http://localhost:3000` after enabling the `observability` Compose profile |

```bash
NFR_OTLP_ENABLED=true docker compose --profile observability up --build -d
python scripts/load.py --requests 20 --concurrency 4
```

The one-hour development tokens can be renewed with `python scripts/dev-env.py --refresh`. Recreate `reviews` after changing its fixed MCP token: `docker compose up -d --force-recreate reviews`. Production machine identity supports cached OAuth client-credentials tokens; see the deployment guide.

## Live model option

The `live` Spring profile replaces `FixtureModel` with `SpringAiModel`; it preserves the same workflow, tools and controls.

```bash
# Load your local auth configuration securely first; do not commit it.
export OPENAI_API_KEY='your-secret-from-a-secret-manager'
export NFR_MODEL='your-approved-tool-capable-model'
java -jar payment-app/target/payment-app-1.0.0-exec.jar --spring.profiles.active=live
```

Alternatively set `NFR_PROVIDER=ollama`, `NFR_OLLAMA_MODEL` and `OLLAMA_BASE_URL`. You must install the chosen Ollama model separately. A provider subscription or API key is not bundled. See [model constraints](docs/MODEL-ADAPTER.md) before selecting reasoning models that require opaque provider state across turns.

## Documentation map

| Document | What it explains |
|---|---|
| [NFR-GUIDE](docs/NFR-GUIDE.md) | Reliability, security, budgets, throughput, context, observability, audit, HA/DR, evaluation and release controls. |
| [ARCHITECTURE-DECISIONS](docs/ARCHITECTURE-DECISIONS.md) | Why these execution boundaries, storage choices and libraries were selected. |
| [REQUIREMENTS-MATRIX](docs/REQUIREMENTS-MATRIX.md) | Your requested capabilities mapped to code, tests and limitations. |
| [API-EXAMPLES](docs/API-EXAMPLES.md) | Requests, responses, authorization, approvals, sessions and feedback. |
| [RUNBOOK](docs/RUNBOOK.md) | Failures, investigation queries, recovery drills, retention and rollback. |
| [DEPLOYMENT](docs/DEPLOYMENT.md) | Local Compose, production profile, migrations, identity, TLS, Kubernetes and environment-specific work. |
| [EVALUATION](docs/EVALUATION.md) | Code/model/human grading, conversations, fairness, model routing and release gates. |
| [THREAT-MODEL](docs/THREAT-MODEL.md) | Trust boundaries, prompt injection, tenant access and residual risks. |
| [VALIDATION](docs/VALIDATION.md) | Measured build/test results and checks not performed in the authoring environment. |

Application JARs are generated locally by Maven; the source ZIP intentionally excludes binaries, credentials, dependency caches and database contents.
