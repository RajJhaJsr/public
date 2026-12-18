# Validation record — 25 October 2026

This record separates executable evidence from deployment work. The project is a production-oriented reference implementation, not a certified production installation.

## Build and automated tests

Final validation uses Maven 3.9.9 `verify`, Java 17, Spring Boot 4.0.9, Spring AI 2.0.2 and Temporal Java 1.36.0. The wrapper pins the same Maven version. The default suite uses synthetic business data, H2 and an in-process Temporal test service; HTTP and MCP tests start actual application servers on local random ports.

| Suite | Tests | Result / purpose |
|---|---:|---|
| DatabaseControlsTest | 11 | Idempotency, tenant boundaries, audit tampering, concurrent budgets, approval, capacity, retrieval and sessions |
| ContextAndGuardTest | 4 | Message-pair compaction, invalid context, output evidence/action validation and restricted tools |
| DurableWorkflowTest | 4 | Recorded Activity retry/replay, durable human wait, expiry and fake-evidence rejection |
| FailureControlsTest | 6 | Budget prevents call, timeout reservation, cached result reuse, dead-letter retry, stale lease fencing and audit rollback |
| NativeModelAdapterTest | 1 | Native tool-call messages returned without internally executing callbacks |
| ServiceTokenTest | 1 | Real local HTTP client-credentials request and token caching |
| PaymentHttpTest | 6 | Actual HTTP investigation/approval/action, trace continuity, sessions, scopes, routes, stale resource and cancellation |
| ReviewHttpTest | 4 | Real child-agent orchestration, coverage reconciliation, stale results and extraction routing |
| McpHttpTest | 1 | Authenticated MCP SDK-to-server call over HTTP |
| EvaluationTest | 3 | Segment gates, synthetic transcript behavior and irrelevant-name grading pair |
| PostgresITTest | 1 | Skipped by default; requires explicitly provisioned PostgreSQL test database |

Final total: **42 discovered, 41 passed, 1 skipped, 0 failures, 0 errors**. The generated `verification/test-summary.json` records the actual final Surefire counts and durations. Default application modules contain no separate tests because cross-application tests live in evaluation; that is not evidence that those apps were untested.

## Executed packaging and static checks

- Executable evaluation JAR: 250 synthetic cases, overall pass rate 0.888, two segments at 0.72, releaseAllowed=false and expected exit code 2.
- Migration entry point launched through the packaged application's PropertiesLauncher against an isolated in-memory H2 database; one Flyway migration applied successfully.
- Python script parsing, Maven XML parsing and YAML syntax parsing passed. This is not Kubernetes API-server or Docker Compose runtime validation.
- Development credentials generation/refresh preserved secrets, emitted one-hour tokens and created a mode-0600 file in a temporary directory; that temporary data was removed.
- Java sources formatted with google-java-format 1.24.0. Documentation relative links and source ZIP contents checked.

Raw Surefire XML is intentionally excluded from the source artifact because it can contain environment properties and local paths. The sanitized JSON summary is included. JaCoCo reports can be regenerated under each module's target/site; this record makes no aggregate coverage-percentage or production-quality certification claim.

## Checks not executed here

| Check | Status and reason |
|---|---|
| Real PostgreSQL transactions/locking | Opt-in test supplied and CI configured; no PostgreSQL service was provisioned in the authoring environment |
| Docker Compose stack | Configuration supplied; Docker runtime not available for execution |
| Kubernetes manifests / HPA / network policy | Scaffolds parsed, not deployed to a cluster |
| Production OIDC and mTLS | Configuration/code supplied; no real issuer or certificates supplied |
| OTLP collector and dashboards | Trace context asserted in-process; exporter/collector deployment not exercised |
| Real payment integration | Local simulator only; no real financial action performed |
| Live model quality, fairness, cost or latency | No live credentials/data supplied; fixture results must not be presented as live measurements |
| Load/soak/chaos, HA, backup restore, DR | Scripts/runbooks/targets supplied; no infrastructure certification or measured SLO claim |
| Vulnerability/license/image scans | CI/dependency maintenance scaffold supplied; scan results not generated |
| OCR / large-corpus semantic retrieval | Not implemented; explicit rejection/scaling boundaries documented |

## Reproduce

```bash
./mvnw clean verify
```

To enable the PostgreSQL test, provision a dedicated disposable `nfr_test` database; set `NFR_TEST_DB_USER` and `NFR_TEST_DB_PASSWORD` securely, then run:

```bash
./mvnw verify -Dnfr.postgres.tests=true \
  -Dnfr.postgres.url=jdbc:postgresql://localhost:5432/nfr_test
```

The test creates and drops only its own randomly named schema. Never point it at a production database. It checks schema SQL/transaction/audit behavior; it is not a full PostgreSQL failover or concurrency certification. The separate migration launcher smoke check validates the Flyway launch path on H2.

Before deployment, execute the outstanding gates in NFR-GUIDE and RUNBOOK with the real domain integrations, identity, infrastructure and approved model. Record the resulting evidence alongside this baseline.
