# Langfuse setup and operations

The bundled stack runs Langfuse 4.75.0 OSS, PostgreSQL, ClickHouse, Redis, MinIO, and Ollama. The native Langfuse dashboard is at [localhost:3000](http://localhost:3000/). The Spring exercise dashboard is at [127.0.0.1:8080](http://127.0.0.1:8080/).

## Start the local stack

Build the lab with `mvnw verify` as shown in the [README](../README.md#start-the-scripted-lab). Start Docker Desktop's Linux engine. From the project directory run:

```powershell
.\lab.cmd langfuse up
```

`up` generates local settings if needed and starts the Compose project. Sign in using `.local/LANGFUSE-LOGIN.txt` and select **Evaluation Learning Lab → Spring Evaluation Lab**. `lab langfuse init` generates the same settings on its own.

Choose the Spring app to run alongside Langfuse:

| Mode | Start it with | Behavior |
|---|---|---|
| Scripted | `.\lab.cmd langfuse lab` | Replays fixtures and sends real traces and scores to Langfuse |
| Live | `.\lab.cmd langfuse live` | Runs generation and the Spring judges on the local Ollama models |

For the live mode, run `.\lab.cmd langfuse models` first. It pulls `qwen2.5:1.5b` for generation and judging and `qwen2.5:0.5b` for the comparison exercise. Run `.\lab.cmd langfuse bootstrap` to set up the two native evaluators, their rules, and the review queue. The live integration suite also configures these resources.

The interactive modes use one terminal until you stop Spring with Ctrl+C. To use another port, add `--port 8081` and set `LAB_BASE_URL` in the terminal running the Java client commands. The first setup pulls images and model weights. Later runs reuse them.

For IntelliJ, use the project root as the working directory and activate the `langfuse` Spring profile. It loads `.local/langfuse-spring.properties` and uses the small models. With the stack running and the models installed, the packaged equivalent is:

```powershell
java -Xms32m -Xmx256m -XX:MaxMetaspaceSize=192m -XX:+UseSerialGC -jar target/spring-evaluation-lab-1.0.0.jar --spring.profiles.active=langfuse
```

The profile uses `.local/lab-live-data` by default. The CLI's interactive app stores data under `.local/java-verification/interactive-demo` or `interactive-live`. The verification tests use `target/verification-data/`. [Tests and report locations](JAVA-TOOLING.md#which-tests-to-run)

## Inspect the native dashboard

`.\lab.cmd langfuse e2e` checks the real Langfuse project with scripted responses and starts its own temporary Spring app. After it passes, the following records are ready to inspect in the native project.

| Page | What to inspect |
|---|---|
| **Prompts** | The two new `order-support` versions and the `production` label after the promotion and rollback exercise |
| **Datasets** | The synced `v1` snapshot and `native-versioning-lesson`, where two saved timestamps show the original and revised reference replies |
| **Experiments** | `langfuse-baseline` and `langfuse-broken-code`. Open the `ORD-1001` comparison to see completeness drop from 3/3 to 2/3. |
| **Tracing** | A case with `generator.model`, the code step, and `offline-evaluation`. Open a generation to see the managed prompt used. |
| **Scores** | Spring check statuses and verdicts linked to the case's root observation |

After the live suite, **Evaluators** shows the native rules. **Human Annotation** contains a pending item with a labeled synthetic prefill. **Datasets** lists the synced `production-java-…` snapshot, whose added case links back to its source trace. The live report also records model digests, replies, and judge results. [Live and managed-Promptfoo tests](JAVA-TOOLING.md#which-tests-to-run)

## Publish prompts and sync datasets

With the interactive Spring app running and Langfuse enabled, list the bundled prompts and publish them as managed text versions:

```powershell
Invoke-RestMethod http://127.0.0.1:8080/api/ops/prompts
Invoke-RestMethod -Method Post http://127.0.0.1:8080/api/ops/prompts/v1/publish
Invoke-RestMethod -Method Post http://127.0.0.1:8080/api/ops/prompts/v2/publish
```

Each publish creates a version under `order-support` labeled `staging`. Use the numeric version in the response as the experiment prompt reference, for example `langfuse:7`. Spring freezes the resolved text at the start of the run. Use `langfuse:production` for online traffic after moving the label in Langfuse. Prompt lookups are cached for 60 seconds by default. If the online label lookup fails, the trace records `LOCAL_FALLBACK` and Spring uses `local:v1`. A failed numeric lookup blocks an offline run.

To publish a local snapshot, review the tasks and reference replies for sensitive content, then call:

```powershell
Invoke-RestMethod -Method Post http://127.0.0.1:8080/api/ops/datasets/v1/sync
```

Each local snapshot becomes a separate named Langfuse dataset. The stored remote dataset and item IDs link later experiments in the same Spring data store. Langfuse also supports its own timestamp-based item history. To try a new snapshot, create it through the [review exercise](BEGINNER-GUIDE.md#8-turn-a-review-into-a-new-dataset-version) and replace `v1` in the sync URL with its version. Dataset sync sends the task and reference reply even when trace content export is off.

## Spring scores and native worker scores

[LangfuseGateway.java](../src/main/java/com/example/evaluation/ops/LangfuseGateway.java) sends Spring evaluation results to the public score API. These appear as `API` scores. Each check has a categorical status. `PASS` and `FAIL` also produce a Boolean score.

The native rules select root observations named `support-request` and sample every matching request. They emit separate `EVAL` scores through the Langfuse worker.

- [support-checks.js](../infra/langfuse/evaluators/support-checks.js) checks support-related keywords and measures word count and concision. The Compose stack uses the `insecure-local` evaluator dispatcher to run this checked-in code.
- [support-judge.txt](../infra/langfuse/evaluators/support-judge.txt) supplies a rubric for an Ollama judge to read the order facts and reply. The worker uses `http://ollama:11434/v1` inside Docker. Spring reaches the same model service through port `11434` on the host.

[LabTelemetry.java](../src/main/java/com/example/evaluation/ops/LabTelemetry.java) uses Java OpenTelemetry to write local spans and batch external exports to `/api/public/otel/v1/traces`. It includes parent links, experiment context, prompt identity, and available model usage. When the Spring worker evaluates a reply, it restores the trace context so its steps link to the original request.

## Connect an existing Langfuse project

Set the project keys in your terminal or IntelliJ run configuration. Use the regional origin for a Cloud project or the base URL of your self-hosted instance. Run the default app configuration for this example.

```powershell
$env:LANGFUSE_ENABLED = 'true'
$env:LANGFUSE_BASE_URL = 'https://cloud.langfuse.com'
$env:LANGFUSE_PUBLIC_KEY = '<project public key>'
$env:LANGFUSE_SECRET_KEY = '<project secret key>'
$env:LANGFUSE_CAPTURE_CONTENT = 'false'
java -jar target/spring-evaluation-lab-1.0.0.jar
```

[.env.example](../.env.example) is a settings reference. Spring reads the actual environment or command-line settings. With trace content capture off, the exporter omits observation inputs and outputs and experiment expected answers. It still sends metadata, prompt identity, and available usage. Local files retain the full examples. The bundled Docker launcher and the `langfuse` profile enable content capture for the fictional lab data.

Check `GET /api/ops/status` for REST and span export failures. The evaluation result stays in the local store if export fails. To retry scores for a saved trace, call `POST /api/ops/traces/{id}/scores/sync`. The app uses stable score IDs for retried writes. [Public API and OpenTelemetry references](REFERENCES.md#langfuse-and-opentelemetry)

## Usage, cost, and latency

The Spring **Analytics** panel shows production-style requests. Use `GET /api/ops/analytics?environment=experiment` to inspect offline runs separately. Compare request p50 and p95, evaluation coverage, and model latency. Online judge time appears in later spans outside the original reply's latency.

Token counts come from the model responses. Check `callsWithTokenUsage` and `callsWithCostEstimate` before comparing sums. Scripted fixtures leave usage unknown. Set the generator and judge input and output rates in USD per million tokens to enable Spring's cost estimates. `-1` represents an unknown rate. Langfuse can also use its own configured model prices. The live tests use teaching rates for those prices. [Pricing settings](../.env.example)

Promptfoo's provider usage covers the entire Spring case, including the generator and Spring judges. Open the individual generation spans for model-specific timing and token counts.

## Stop and troubleshoot

```powershell
.\lab.cmd langfuse status
.\lab.cmd langfuse logs
.\lab.cmd langfuse idle
.\lab.cmd langfuse stop
```

`idle` unloads the lab's models from RAM. `stop` pauses the Compose services and preserves their volumes. `up` resumes them. Keep the generated credentials in `.local/` with the existing volumes so the saved database and project accounts remain usable.

| Symptom | Check |
|---|---|
| Docker engine unavailable | Start Docker Desktop's Linux engine and wait for it to be ready. |
| A trace or score is missing | Allow time for batching and the two independent evaluation paths. Check `/api/ops/status` and `lab langfuse logs`. |
| Evaluation times out | Confirm the model tags and Ollama service are available. The Docker launcher's model calls use a 240-second read timeout per call. |
| High memory use | Use `docker stats --no-stream`. Stop extra interactive Spring apps and unload idle models. Ollama loads one model and processes one request at a time in this stack. |
| A test app uses an occupied port | Set `LANGFUSE_VERIFY_PORT` to a free port before starting verification. |
