# Project 8 — Batch Processing & Cost Optimization

Standalone Java 21 / Spring Boot 4.2.0 / Spring AI 2.1.0 learning project. Implements the 11 stages of Project 8 and Task Statement 4.5 using invoice-total extraction. No API key, external infrastructure or paid requests needed for the default lab.

## Quick start

Open the root `pom.xml` in IntelliJ, set SDK 21, then:

```sh
mvn clean test
mvn clean package
java -jar target/project8-batch-processing-1.0.0.jar --stage=all
mvn spring-boot:run "-Dspring-boot.run.arguments=--stage=8.8"
```

Each stage is independently runnable (`--stage=8.1` through `8.11`). Use `Project8Application` as the IntelliJ entry point. The Spring AI `ChatClient` invokes a scripted `ChatModel` for synchronous prompt experiments and the offline stub batch adapter. The stub advances on polling, not a real remote asynchronous job. No background thread or paid requests.

### Run without Maven (Java 21 only)

On Linux/macOS/Git Bash:

```sh
bash scripts/test-core.sh
bash scripts/run-core.sh
```

On Windows PowerShell:

```powershell
New-Item -ItemType Directory -Force target/core | Out-Null
$src = Get-ChildItem src/main/java/com/example/batch/core/*.java | ForEach-Object FullName
javac --release 21 -d target/core $src src/test/java/com/example/batch/CoreChecks.java
java -cp target/core com.example.batch.CoreChecks
java -cp target/core com.example.batch.BatchLab
```

The pure Java route executes exactly the same core workflow but uses `Fixtures::scripted` instead of Spring AI. See `docs/SAMPLE-RUN.txt` and `docs/CORE-CHECKS.txt` for actual run output.

## Structure

| File | Responsibility |
|---|---|
| Project8Application | Boot entry point, stage dispatch, opt-in live commands |
| SpringPromptModel | ChatClient and stub model |
| AnthropicBatchModelClient | Optional real HTTP/JSONL adapter |
| core/Domain | Request, status, outcome, usage and validation contracts |
| core/BatchModelClient | Provider-independent batch port |
| core/StubBatchModelClient | Simulated lifecycle, out-of-order results, failures, cancellation |
| core/BatchWorkflow | Polling, correlation, retry plan and chunking |
| core/Planning | Workload choice, deadline budget, cost and sample evaluation |
| core/Fixtures | Synthetic documents, labels and scripted extraction |
| core/BatchLab | 11 runnable demonstrations |
| BatchIntegrationTest | JUnit tests for Spring AI and provider response parsing |
| CoreChecks | 47 dependency-free assertions |

## Optional live Anthropic API

**Paid operation.** The REST adapter is intentionally separate from Spring AI `ChatModel`. The API version is `2026-10-21`. Use an enabled model ID from your account. Never put API keys into source, shell history, or Git. Supply `ANTHROPIC_API_KEY` and `ANTHROPIC_MODEL` through your environment or a secure IDE run configuration. The key must be authorized for the relevant workspace. Only synthetic fixture documents are submitted by this CLI.

```sh
java -jar target/project8-batch-processing-1.0.0.jar --command=live-submit --allow-paid --manifest=live-manifest.json
java -jar target/project8-batch-processing-1.0.0.jar --command=live-status --allow-paid --batch=YOUR_BATCH_ID
java -jar target/project8-batch-processing-1.0.0.jar --command=live-results --allow-paid --batch=YOUR_BATCH_ID --manifest=live-manifest.json --output=live-results.json
```

Save the returned batch ID alongside the manifest. `live-results` only works after `ended`. Manifest and result files use create-new semantics to avoid accidental overwriting. The user must supply the matching manifest for the selected batch. An ambiguous submission failure can mean the provider accepted the batch: investigate provider state before retrying. Do not delete a manifest just to repeat submission. To cancel:

```sh
java -jar target/project8-batch-processing-1.0.0.jar --command=live-cancel --allow-paid --batch=YOUR_BATCH_ID
```

Cancellation is asynchronous and may still incur usage charges for work already processed. Live retry planning is a programmatic extension using `BatchWorkflow.retryPlan`; the CLI does not automatically resubmit paid jobs. The adapter reads JSONL line by line but collects results in memory for this small lab. No live API request was made during authoring. Check current provider documentation for model eligibility, limits and retention.

## Documentation

- `docs/TUTORIAL.md`: all 11 stages, code paths, exercises and production considerations.
- `docs/VALIDATION.md`: exactly what was and was not tested.
- `docs/SAMPLE-RUN.txt`: actual core CLI trace.
- `docs/CORE-CHECKS.txt`: actual core assertions.

Do not deploy this learning example as a financial processing service. It omits durable queues, transactional outbox, production authorization, full invoice validation and real evaluation of model quality.
