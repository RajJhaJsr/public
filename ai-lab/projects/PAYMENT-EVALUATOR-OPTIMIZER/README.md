# Payment Evaluator–Optimizer — Spring AI (Java 21)

**A runnable, no-RAG financial business application** demonstrating: Generator → deterministic validator → independent judge → code-owned quality gate → feedback-based optimizer → revalidation, with corrective business fact retrieval, bounded attempts, human review and persistent audits.

## 1. Modes

| Mode | How it works | Requirements |
|---|---|---|
| `demo` (default) | Deterministic synthetic generator, judge and optimizer; **real Java correction workflow**, DB and REST | Java 21 + Maven |
| `local` | Separate **Spring AI `ChatClient`** generator, judge and optimizer; OpenAI-compatible local model endpoints | Java 21 + Maven + Ollama/DMR and models |

The demo is designed to show the real **control flow** before involving probabilistic models. Demo model responses are **fixtures**, not a quality claim about an LLM. This is *not* a Claude Code integration, and no Anthropic/Claude SDK is required.

## 2. Prerequisites

- JDK 21
- Maven 3.9+
- Optional: Docker/Podman + PostgreSQL 17
- Optional local inference: Ollama or Docker Model Runner (DMR), exposing an OpenAI-compatible endpoint; choose models yourself

This archive does not include the Maven Wrapper binaries. Use your installed `mvn`.

## 3. Start in demo mode (no API keys, no LLM server)

```bash
mvn clean test
mvn spring-boot:run
```

The service listens at `http://localhost:8090`. H2 persists in `./data/payment-ai.mv.db`. No real banking systems or customer data are accessed.

### Run the deterministic checks without Maven

```bash
bash scripts/offline-check.sh
```

Windows PowerShell:

```powershell
.\scripts\offline-check.ps1
```

## 4. Exercise Evaluator–Optimizer

### Scenario A: wrong settlement claim is corrected

```bash
curl -sS -X POST http://localhost:8090/api/v1/responses \
  -H 'Content-Type: application/json' \
  -H 'X-Demo-Principal: cust-a' \
  -H 'Idempotency-Key: demo-001' \
  -d '{"paymentId":"PAY-1001","question":"When will my USD 12000 wire arrive?","async":false}'
```

The demo generator intentionally makes an incorrect claim about settlement and a 24-hour ETA. The deterministic validator rejects the structured status and ETA; the optimizer removes the unsupported claim. Then the judge asks for missing exception details, causing one permitted backend fetch, followed by a corrected result. Open `/events` to inspect each attempt.

### Scenario B: missing facts → corrective fetch

Use `PAY-1002` and another idempotency key. The first draft contains no review cause. The judge requests additional authorized facts through the exception service, then regeneration. The final answer includes the recorded beneficiary mismatch.

### Scenario C: conflicting sources → human review

```bash
curl -sS -X POST http://localhost:8090/api/v1/responses \
  -H 'Content-Type: application/json' -H 'X-Demo-Principal: cust-a' \
  -H 'Idempotency-Key: demo-003' \
  -d '{"paymentId":"PAY-1003","question":"Is my payment complete?","async":false}'
```

Expected state `HUMAN_REVIEW`. No unverified response is published.

### Scenario D: first-pass accept

Use `PAY-1004`. Expect `ACCEPTED` with `0` revisions.

### Inspect an execution

```bash
curl -H 'X-Demo-Principal: cust-a' http://localhost:8090/api/v1/responses/<execution-id>
curl -H 'X-Demo-Principal: cust-a' http://localhost:8090/api/v1/responses/<execution-id>/events
```

Each event is persisted with stage, attempt, action and structured payload.

## 5. Async processing & human review

Submit `"async":true` to receive `202 Accepted` and a `QUEUED` record. A scheduled background worker claims jobs using an atomic DB state transition and processes them. Poll `GET /api/v1/responses/{id}`.

For a case in `HUMAN_REVIEW`, view `/api/v1/responses/{id}/review`. A **different reviewer credential** is needed to resolve it:

```bash
curl -X POST http://localhost:8090/api/v1/reviews/<execution-id>/decision \
 -H 'Content-Type: application/json' -H 'X-Reviewer-Token: change-me-for-local-demo' \
 -d '{"decision":"ACCEPT","reviewerId":"operator-1","note":"Evidence checked","correctedAnswer":"The payment remains pending review, with no confirmed arrival time."}'
```

Or use `"decision":"REJECT"`, without a corrected answer. A second decision cannot overwrite the first. This authorizes **an informational reply only**, never a financial mutation.

For a production deployment: replace demo principal headers and reviewer token with OIDC/JWT, role-based access, separation of duties, PII minimization, and audit retention policies.

## 6. Local real-model mode

To run independently configured generator and judge models (these can be on separate servers):

1. Start Ollama/DMR and ensure your chosen models are loaded and accessible through a compatible `/v1` endpoint.
2. Set `GENERATOR_BASE_URL`, `GENERATOR_MODEL`, `JUDGE_BASE_URL`, `JUDGE_MODEL`, and optionally `LOCAL_MODEL_API_KEY`.
3. Run:

```bash
mvn spring-boot:run -Dspring-boot.run.arguments="--app.mode=local"
```

Default configuration provides example Ollama model names. **Models are not downloaded or bundled.** Ensure they follow JSON schema output instructions; the `ChatClient.entity(..., spec -> spec.validateSchema())` path tries to repair malformed responses. Those internal format repairs can make extra LLM calls, in addition to the explicit optimizer iterations.

**Warning:** Local model transport and inference deadlines depend on your selected server. Set client/network timeouts in deployments, not just the orchestration deadline. Start with demo mode and review offline evals before enabling the judge in a customer hot path.

## 7. PostgreSQL (optional)

```bash
docker compose up -d postgres
mvn spring-boot:run -Dspring-boot.run.arguments="--spring.profiles.active=postgres"
```

`schema.sql` is intentionally simple and portable between H2 and PostgreSQL for this learning project. For a true production rollout, move to versioned Flyway/Liquibase migrations, least-privilege DB roles, encryption at rest, backups and multi-instance worker leasing.

## 8. Offline quality regression

```bash
curl -X POST http://localhost:8090/api/v1/evaluations/golden \
 -H 'X-Reviewer-Token: change-me-for-local-demo'
```

It reads `src/main/resources/evaluation/golden-cases.jsonl` and returns per-case outcomes, expected vs actual status, revisions and pass rates. JUnit covers forced bad judges, unresolved conflicts, invalid evidence and revision limits.

In `app.mode=local` you can also invoke the **Spring AI built-in** `RelevancyEvaluator` and `FactCheckingEvaluator` directly:

```bash
curl -X POST http://localhost:8090/api/v1/evaluations/builtin \
 -H 'X-Reviewer-Token: change-me-for-local-demo' -H 'Content-Type: application/json' \
 -d '{"question":"Has this settled?","evidenceJson":"{\"status\":\"PENDING_REVIEW\",\"settled\":false}","answer":"The wire is pending review.","materialClaim":"The wire is pending review."}'
```

This endpoint runs *two real judge calls*, not the demo judge. It is not exposed in demo mode.

## 9. Project guide

| File | Subject |
|---|---|
| `docs/architecture.md` | Architectural components and synchronous/async execution |
| `docs/business-use-cases.md` | 10 business scenarios and outcomes |
| `docs/evaluator.md` | Hard validation, custom judge, Spring AI built-ins |
| `docs/optimizer.md` | Correction algorithms, failure handling, stopping policy |
| `docs/golden-datasets.md` | Metrics, dataset methodology and regression |
| `docs/human-review.md` | Reviewer decisions and authorization boundary |
| `docs/reliability.md` | Retry matrix, timeouts, restart semantics |
| `docs/security.md` | Privacy and production hardening caveats |
| `docs/observability.md` | Traces, event audit, business outcomes |
| `docs/adr/0001-explicit-orchestrator.md` | Why not a generic autonomous agent |

## 10. Verification status

- Verified in the authoring environment: JDK 21 compiled the dependency-free domain engine, and `scripts/offline-check.sh` passed 20 assertions.
- **Not verified here:** full Maven dependency resolution/compilation, Spring Boot runtime integration tests, database behavior, and real model inference. Maven and outbound artifact downloads were unavailable. Run `mvn clean test` locally before treating this as production-ready.
- This repository is a **production-oriented educational reference**, not a security-certified banking deployment. No customer financial actions are executed.

## References

- [Spring AI Evaluation Testing](https://docs.spring.io/spring-ai/reference/api/testing.html)
- [Spring AI Structured Output and Schema Validation](https://docs.spring.io/spring-ai/reference/api/structured-output/validation.html)
- [Spring AI Multiple Chat Models](https://docs.spring.io/spring-ai/reference/api/chatclient.html)
