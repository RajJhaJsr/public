# Verification report

Verified on 29 October 2026 with Linux, Java 17, Maven 3.9.9, Spring Boot 4.0.9, and Spring AI 2.0.2.

## Results

- Maven `verify`: **PASS**. Source compiled and an executable Spring Boot JAR was packaged.
- **42 automated tests passed; 0 failures, 0 errors, 0 skipped.**
- **8 HTTP scenarios passed against the packaged JAR**, using an ephemeral loopback port.
- Architecture PNG rendered and visually inspected.

| Suite | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| ApiIntegrationTest | 6 | 0 | 0 | 0 |
| GoldenRetrievalTest | 9 | 0 | 0 | 0 |
| MarkdownChunkerTest | 12 | 0 | 0 | 0 |
| OllamaTransportIntegrationTest | 2 | 0 | 0 | 0 |
| RagServiceTest | 5 | 0 | 0 | 0 |
| RetrievalServiceTest | 8 | 0 | 0 | 0 |

## Packaged application evidence

| Observation | Result |
|---|---:|
| Source documents | 3 |
| Parent sections | 7 |
| Child chunks | 19 |
| Callback query: child-only context characters | 579 |
| Same query/hits: parent context characters | 1641 |

`examples/comparison-response.json` is actual captured output. The parent context includes reviewer requirements and the negative-list override; the callback child alone does not include the override. These counts are observations, not a quality benchmark or latency SLA.

The eight smoke scenarios cover status, original documents, child inspection, same-search comparison, table evidence, unknown-topic retrieval, disabled generation, and invalid requests.

## Verification boundaries

| Area | Status | Meaning |
|---|---|---|
| Parsing and structural chunking | PASS | Real documents and edge-case fixtures |
| Parent retrieval | PASS | Expansion, deduplication, source versions, and whole-unit budgeting |
| Synthetic golden tasks | 9 PASS | Eight positive parent/evidence tasks and one unknown-topic case in keyword mode |
| Spring Boot HTTP API | PASS | Embedded-server tests plus packaged-JAR smoke checks |
| Spring AI/Ollama integration | PASS with local protocol fixture | Real adapters, HTTP serialization, prefixes, model names, cosine store, and ChatClient |
| Real Ollama inference | NOT RUN | No actual Ollama/model runtime available in this build environment |
| LLM answer quality | NOT BENCHMARKED | Requires actual model runs and independently reviewed expected answers |
| Windows execution | NOT RUN | Windows wrapper and PowerShell instructions provided; Java tests executed on Linux |
| Production security/performance | OUT OF SCOPE | Local teaching app; no multi-tenant ACLs, durable index, or payment decisions |

The protocol fixture returns synthetic three-dimensional vectors and a canned answer. Its success validates integration, not model capability. Known citation IDs do not establish factual grounding.

## Reproduce

Run `./mvnw clean verify` (macOS/Linux) or `.\mvnw.cmd clean verify` (Windows). No model weights are needed for automated tests.

For the optional smoke check, start `java -jar target/spring-rag-chunking-lab-1.0.0.jar`, then run `python scripts/check-demo.py` in another terminal. Python is only needed for this optional script, not the Spring application or Maven tests.

For actual local-model verification, follow the README's Ollama setup, inspect `/api/compare` first, then `/api/ask`. Evaluate retrieval coverage, claim support, and citations separately using new paraphrased questions.
