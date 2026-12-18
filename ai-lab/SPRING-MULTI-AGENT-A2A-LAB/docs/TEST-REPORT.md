# Verification report

Verified on 2026-10-30 using Java 17.0.20, Maven 3.9.9, Spring Boot 4.0.9 and Spring AI 2.0.2.

**53 Java tests passed; 60 packaged-application assertions passed.** No test failures or skips. The final verification ran a clean build before the three-process checks.

## Executed commands

```bash
./mvnw clean verify
python3 scripts/e2e.py
```

In the build environment Maven 3.9.9 was invoked through an environment-specific settings wrapper; it executed the same project goals. That wrapper is not required or included in this deliverable.

## Java test results

| Suite | Tests | Result |
|---|---:|---|
| ContextAndPolicyTest | 17 | Passed |
| CoordinatorTest | 8 | Passed |
| GatewayBoundaryTest | 3 | Passed |
| OllamaContractTest | 4 | Passed |
| SdkInteroperabilityTest | 8 | Passed |
| TaskEngineTest | 13 | Passed |

The SDK interoperability tests use the official A2A Java Client 1.4.0.Final against a live local Spring HTTP server. The lab gateway is not used as the sole oracle for its own protocol implementation. Tests cover discovery, send/poll/artifact extraction and cancellation, plus malformed requests, unsupported operations and protocol-version errors.

Gateway boundary tests reject an unexpected card URL before dispatch, reject a remote task from another run, and inspect actual context/trace propagation on the wire. Policy tests reject invented evidence IDs, stale shipment evidence and the wrong policy version.

The parallelism test uses a latch that requires both branches to enter before either can finish. Trajectory tests assert required partial ordering rather than one fixed ordering of independent threads. Runtime tests cover idempotency, terminal-state stability, cancellation, missing-input continuation and preservation of task/context identity.

## Packaged-application checks

The E2E script starts three separate JVMs from the built JAR, uses actual HTTP/A2A requests, and stops them afterward. It verifies:

- Six authored scenarios: success, slow delivery, failed refund, conflicting snapshots, missing input and both specialists failing.
- Delivery-only scope, request deduplication and conflicting idempotency keys.
- Local cancellation with remote A2A cancellation acknowledgment.
- A real process outage: the refund JVM is terminated; the delivery result remains usable.
- Context minimization, human-review flags, acceptable trajectories and invalid-input handling.

`reports/e2e-demo.json` contains actual captured reports and action traces. `reports/test-summary.json` contains compact machine-readable counts. Run IDs, timestamps and parallel branch ordering change on each run.

## What these tests do not prove

All E2E reasoning used `DEMO_SCRIPTED` mode. The Spring AI/Ollama contract tests used an HTTP stub to verify prompts, model selection, token options and response validation. No real Ollama model was invoked, and no live-model groundedness, completeness, safety or usefulness score was measured.

The synthetic scenarios are author-labelled, not expert-reviewed. There was no load/soak test, distributed recovery test, penetration test, full A2A conformance test or production SLO measurement. In-memory storage and the lack of authentication remain explicit limitations.

## Debugging a failed local run

Check `.runtime/coordinator-PORT.log`, `delivery-PORT.log` and `refund-PORT.log`. The launcher uses loopback addresses and verifies health before starting checks. Port conflicts or unavailable Java are startup errors; no model service is needed in demo mode. In Ollama mode, verify the configured model is already installed, the endpoint is reachable and the machine can serve the workload within the budget.
