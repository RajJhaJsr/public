# Spring multi-agent orchestration and A2A — a learning lab

Investigate a delayed order using a coordinator, a delivery specialist and a refund specialist. You will learn planning, delegation, concurrent fan-out, minimal context, A2A tasks, reconciliation, completeness checks, cancellation and partial failure.

**Start in demo mode.** It runs real Spring processes and real A2A HTTP calls with scripted reasoning. No LLM, vector database, Docker, API key or Temporal is needed. Optional Ollama mode adds Spring AI model calls for planning and specialist explanations. Model-generated prose remains an unverified internal draft; code owns facts and recommendations.

![Three-process architecture](docs/ARCHITECTURE.png)

## 1. Run the project

Prerequisites: Java 17+, and Python 3 for the convenience launcher. Maven Wrapper downloads Maven and dependencies on the first build. Windows users can use `mvnw.cmd` and `python`.

```bash
./mvnw clean verify
python3 scripts/lab.py
```

The launcher starts three JVMs and stops them together on Ctrl+C:

| Process | Address | Responsibility |
|---|---|---|
| Coordinator | `http://127.0.0.1:8080` | Plan, project context, delegate, aggregate, reconcile, check completeness |
| Delivery specialist | `http://127.0.0.1:8081` | Read shipment evidence and explain a delay |
| Refund specialist | `http://127.0.0.1:8082` | Apply the fictional refund policy to its supplied snapshot |

In a second terminal, from the project directory:

```bash
curl -s http://127.0.0.1:8080/api/investigations \
  -H 'Content-Type: application/json' \
  -H 'X-Request-Id: lesson-1' \
  --data-binary @examples/happy.json
```

Copy the returned `runId`, then poll:

```bash
curl -s http://127.0.0.1:8080/api/investigations/REPLACE_WITH_RUN_ID
```

Expect `COMPLETED`, two findings, no missing skills, and `REFUND_REVIEW_RECOMMENDED`. That means **the investigation completed**, not that a refund was approved or issued. The app has no payment, messaging or refund-execution capability.

Use a new `X-Request-Id` when changing the request. Repeating an identical request with the same ID returns the original investigation. Reusing its ID with different content returns HTTP 409.

## 2. Try the failure lessons

Change `orderId` in the request, or use the supplied HTTP examples. All data and policy rules are fictional.

| Order | Deliberate condition | Expected investigation state |
|---|---|---|
| `ORD-1001` | Both checks succeed | `COMPLETED` |
| `ORD-1002` | Delivery takes longer than the run budget | `PARTIAL`; keep refund finding |
| `ORD-1003` | Refund policy check fails | `PARTIAL`; keep delivery finding |
| `ORD-1004` | Shipment is delivered; refund used an in-transit snapshot | `NEEDS_REVIEW` |
| `ORD-1005` | Tracking reference missing | `NEEDS_INPUT` |
| `ORD-1006` | Both specialists fail | `FAILED` |

Cancel an active investigation:

```bash
curl -s -X POST http://127.0.0.1:8080/api/investigations/REPLACE_WITH_RUN_ID/cancel
```

Inspect `trajectory`, not only `decision`. It records which actions actually happened, without storing model chain-of-thought. Parallel branches can appear in either order.

## 3. Run the end-to-end checks

```bash
python3 scripts/e2e.py
```

This starts and stops its own three JVMs on temporary ports, exercises failures and cancellation, and kills one specialist process to test a real network outage. Results go to `reports/e2e-demo.json`. Java tests include a real official A2A SDK client, so interoperability is tested independently of our client adapter.

See [TEST-REPORT.md](docs/TEST-REPORT.md) for the actual delivered build results and limitations.

## 4. Follow the teaching path

1. [LEARNING-GUIDE.md](docs/LEARNING-GUIDE.md): concepts, full data example, flow, code reading order and exercises.
2. [A2A-WIRE-GUIDE.md](docs/A2A-WIRE-GUIDE.md): agent cards, messages, tasks, artifacts, IDs and protocol scope.
3. [PRODUCTION-GAPS.md](docs/PRODUCTION-GAPS.md): what the lab implements and what a production system still needs.
4. [examples/requests.http](examples/requests.http): editable requests for an IDE REST client.

## 5. Optional: use a local generation model

Have Ollama running at `http://127.0.0.1:11434` with a model already downloaded. The following model name is an example, not a requirement or a quality recommendation; choose one your machine can run.

```bash
python3 scripts/lab.py --mode ollama --model qwen3:8b --no-faults
```

The launcher gives live runs a 60-second budget. A single model server may serialize concurrent generation requests even though agent HTTP calls fan out. Hardware and model throughput determine actual latency. Model calls have output limits and HTTP timeouts; there is no automatic model download or automatic model retry.

For a different model/endpoint per specialist, start each JAR directly with `--lab.model=... --lab.ollama-url=...`; see the guide. A malformed coordinator plan falls back to the deterministic required-check plan. A specialist model failure becomes an explicit failed specialist task.

**Live model inference and semantic quality were not evaluated for this deliverable.** The Ollama adapter is tested against an HTTP stub. Demo outputs and regression fixtures are author-created, not expert-reviewed or evidence of LLM reasoning quality.

## Pinned stack and scope

Java 17 · Spring Boot 4.0.9 · Spring AI 2.0.2 · official A2A Java SDK 1.4.0.Final · A2A protocol 1.0 JSON-RPC.

This project implements the discovery/send/get/cancel **learning subset** through a small Spring MVC adapter and official SDK wire types. It does not claim full A2A server conformance. It binds to loopback and has no authentication, durable task storage or crash recovery. Read [the production gap table](docs/PRODUCTION-GAPS.md) before adapting it for a shared environment.
