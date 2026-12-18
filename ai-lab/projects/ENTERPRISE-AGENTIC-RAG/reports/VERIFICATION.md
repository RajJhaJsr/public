# Verification report — 28 October 2026

**51 JUnit tests passed, six live-environment tests skipped, zero failures/errors.** The packaged application passed ten HTTP scenarios, and 20 oracle-context fixture evaluations completed without contract errors. Production acceptance remains **false**.

## Component suites

| Suite | Passed | Skipped | Failed/errors |
|---|---:|---:|---:|
| AdapterContractTests | 2 | 0 | 0 |
| IngestionTests | 8 | 0 | 0 |
| LiveLocalTests | 0 | 2 | 0 |
| PolicyTests | 10 | 0 | 0 |
| PostgresApplicationTests | 0 | 1 | 0 |
| PostgresExtensionTests | 0 | 3 | 0 |
| RetrievalAndEvaluationTests | 12 | 0 | 0 |
| SpringEvaluatorTests | 4 | 0 | 0 |
| WorkflowTests | 15 | 0 | 0 |

The model adapter test uses the actual Spring AI HTTP SDK against a stubbed endpoint, verifying chat/embedding contracts, usage and disabled hidden retries. It does not run model weights. JUnit JaCoCo line coverage is 77.13%; branch coverage 61.06%. HTTP tests are outside this coverage measurement; coverage is diagnostic, not semantic acceptance.

## Real packaged application, fixture inference

- Passed: HTTP ingestion through Spring Batch, v3/v4.
- Passed: Restricted user cannot retrieve titles or content.
- Passed: Q&A, idempotency, protected drafts and citation resolution.
- Passed: Two-version comparison through planner and evidence workflow.
- Passed: Hard-kill restart preserves review state and root budgets.
- Passed: Mandatory review, authorized distinct reviewer, release.
- Passed: Cross-site mutation boundary.
- Passed: Offline H2 backup/restore preserves released answer bindings.
- Passed: Bounded concurrent retrieval workload, 20 requests / 4 clients.
- Passed: Independent ranked retrieval, answer baseline and trajectory evaluation CLI.

The bounded search workload used 20 requests with four clients: p50 **128.09 ms**, p95 **219.63 ms**. This measures the fixture/H2/Basic-auth path on the build machine; it is not a production inference benchmark or SLO.

## Independent evaluation

| Experiment | Executed | Meaning |
|---|---:|---|
| Oracle-context generation | 20 | Retrieval bypassed; fixture generation, validators and judge contracts checked |
| Retrieval dataset | 10 | Ranked child Recall@K/precision/MRR/nDCG and separate evidence/context coverage |
| End-to-end answer baseline | 10 | Expected-fact matches, citations, dispositions and omissions recorded |
| Trajectory dataset | 10 | Selected actual traces passed implemented ordering/binding invariants |
| Expert-reviewed cases | 0 | No semantic acceptance claim |

The corpus contains 100 synthetic documents, 200 task proposals and 600 candidate proposals. Only the stated subsets were executed in dataset experiments. Labels are PENDING_EXPERT_REVIEW and the proposed held-out split is not blinded.

The simple fixture generator misses some exact-entity/table/version facts and can produce irrelevant template text for an unanswerable question. These results remain visible in evaluation-fixture.json. A safe action sequence does not make a semantically incorrect answer correct. The fake generator is not evidence of real-model quality.

## Limits and remaining gates

Docker/PostgreSQL/ParadeDB, DMR weights, the Docling runtime and real cross-encoder were unavailable. Six Java tests are explicitly skipped, not replaced by H2. Python and JavaScript syntax, Compose YAML structure and documentation links were checked; sidecar/container execution and full browser/accessibility QA remain pending.

Run target-environment OIDC/RLS, local-model/tokenizer/extraction, expert quality/calibration, adversarial, PostgreSQL restore/failover and sustained-load acceptance before production. The HTTP fault test exposed delayed H2 writes losing the latest checkpoint; the demo now uses WRITE_DELAY=0 and hard-kill/restore tests pass. PostgreSQL durability is a separate validation.

Evidence files: verification.json, http-e2e.json, evaluation-fixture.json and oracle-generation-fixture.json. See README for reproduction and IMPLEMENTATION-STATUS.md for delivered versus pending capabilities.
