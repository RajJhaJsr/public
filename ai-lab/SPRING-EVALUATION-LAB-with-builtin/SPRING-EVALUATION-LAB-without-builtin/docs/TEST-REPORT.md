# Validation report

Artifact: `spring-ai-evaluation-lab` version 1.0.0. Session date: 6 November 2026.

**Result: build/package succeeded, 66 automated tests passed, and 39 assertions passed against the packaged application. No real local-model accuracy measurements were performed.**

## Build and environment

| Item | Used |
|---|---|
| Java | Temurin 21.0.8, compiling with Java 17 release compatibility |
| Maven | 3.9.16 |
| Spring Boot | 4.0.9 |
| Spring AI | 2.0.2 |
| Build | `mvn -B verify`, with the environment's Maven dependency cache |
| Distribution | Source ZIP with Maven wrapper; dependencies and built JAR are not bundled |

The wrapper commands are `./mvnw verify` or `.\mvnw.cmd verify` (the wrapper pins Maven 3.9.9). The build compiled the Java sources, ran tests, and produced an executable Spring Boot JAR. No model server, vector database or application database was required for these tests.

## Automated tests

| Test class | Test invocations | What it verifies |
|---|---:|---|
| CustomRubricJudgeTest | 44 | Four separate dimensions, partial scores and strict 1.0 pass rule, score/reason validation, label exclusion, strict JSON, criterion IDs, sanitized failures and all fixture contracts |
| PipelineTest | 13 | Gating, unscored skipped calls, exact trajectory, error fallback, single rubric call, scores/reasons, prompt version, no averaging, separate generator/judge prompts, topic-derived requirements |
| GoldenMetricsTest | 2 | Defect-positive confusion matrix, errors/skips, coverage and undefined ratios |
| OllamaContractTest | 3 | Actual Spring AI HTTP adapter, one generation plus one rubric call, configured models/options, evidence, prompts, server errors, no retry and read timeout |
| HttpApplicationTest | 3 | Embedded Spring HTTP server, generation/evaluation, scores/reasons and rubric JSON, removed obsolete prompt metadata, validation, unknown lesson and unsafe draft |
| ConcurrencyTest | 1 | HTTP 429 disposition under saturation and release of the concurrency slot |
| **Total** | **66** | **0 failures, 0 errors, 0 skipped** |

The Ollama contract tests use a local **stub HTTP server**, not a model. They exercise request serialization, separate model configurations, response handling and timeouts. Those tests do not establish semantic accuracy.

`reports/test-summary.json` contains the extracted test counts and durations. Full JUnit XML files are generated under `target/surefire-reports/` when you run the build; environment property dumps are not included in the distribution.

## Packaged application smoke checks

An executable JAR was launched in demo mode. The reproducible `scripts/smoke-demo.py` exercise passed **39 assertions**, including:

- Demo-mode identification and all 13 bundled lessons.
- Generation followed by evaluation, plus evaluation of an existing candidate.
- Valid scores and nonempty reasons for all bundled lessons; unscored errors and skipped checks.
- Empty draft rejection and complete judge skipping after the cheap gate fails.
- Unknown demo wording returning REVIEW_REQUIRED rather than a synthetic pass.
- Required-field, length and enum validation; sanitized HTTP 400; unknown lesson HTTP 404.
- A complete golden-suite report with no fixture execution errors.

`reports/demo-smoke.json` contains the checks. `reports/demo-golden.json` contains the full 13-case scripted comparison. `scripts/run-golden.py --strict` was also run successfully against the packaged application.

The demo has perfect agreement because the fixture backend deliberately returns known labels. **That result validates wiring and control flow only. It is not an LLM benchmark.**

## What was not verified

- No real Ollama inference was run. Real generation, real semantic judgments, hardware latency and model-memory requirements were not measured.
- The example model tags are independently configurable starting points; their suitability as judges has not been established here.
- The 13 labels are draft author labels, not expert-reviewed judgments. No domain reviewers participated.
- Production security, durability, load/soak behavior and deployment controls are outside this learning project. Its local concurrency guard is tested, but production-scale capacity is not.

## Your next validation step

Run one live lesson using Ollama, confirm correct model names and valid responses, then run the fixed-candidate suite. Inspect every disagreement and protocol error before editing prompts. Ask a domain reviewer to adjudicate the labels. Once the judge is measured, evaluate fresh generator outputs on held-out tasks. Keep these stages separate in your reports.
