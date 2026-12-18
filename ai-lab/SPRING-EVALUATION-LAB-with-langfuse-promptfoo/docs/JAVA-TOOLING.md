# Commands, tests, and reports

Run commands from the project directory. On Windows, use `.\mvnw.cmd` and `.\lab.cmd`. On Linux or macOS, use `sh mvnw` and `sh lab`. The command tables use `mvnw` and `lab` as shorthand.

`mvnw verify` builds the application JAR and the `-tools.jar`. The application JAR starts Spring. The launcher runs `LabCli` using the tools JAR and the libraries in `target/tooling-lib/`. Run `lab help` for the available commands.

## Which tests to run

| Command | What it covers | Setup |
|---|---|---|
| `mvnw verify` | Unit and HTTP contract tests plus packaging | JDK 17+ |
| `lab smoke` | `PackagedApplicationIT` exercises the packaged HTTP app, the gate, and the review-to-dataset flow | Built JARs |
| `lab langfuse e2e` | `LangfuseCoreIT` checks prompts, datasets, traces, scores, and experiments using scripted replies | Docker |
| `lab langfuse verify` | Core plus `LangfuseLiveIT`, including real Ollama calls and native Langfuse worker scores | Docker and `lab langfuse models` |
| `lab langfuse promptfoo` | Core plus `PromptfooLangfuseIT`, which verifies the Java HTTP provider and checks that results reach Langfuse | Docker, Node, and Promptfoo |
| `lab langfuse online` | `LangfuseOnlineIT` runs a focused live request and waits for Spring and native scores | Docker and local models |

The smoke and integration commands launch and stop their own temporary Spring app on port `8085`. Set `LANGFUSE_VERIFY_PORT` if that port is occupied. The Docker commands ensure Compose is running. [Docker and model setup](LOCAL-LANGFUSE.md#start-the-local-stack)

### Run all JUnit suites

With the Docker engine running and Node installed, use:

```powershell
.\mvnw.cmd -B verify
.\lab.cmd smoke
.\lab.cmd langfuse models
npm.cmd install --global --prefix "$env:APPDATA\npm" promptfoo@0.125.1
.\lab.cmd langfuse verify --with-promptfoo
.\lab.cmd langfuse online
```

Use `langfuse verify --core-only` for a scripted Docker verification that produces a summary. `langfuse e2e-live` and `langfuse verify --live-only` need a passing core report from the same local Langfuse project because the live test uses the managed prompt versions from that report.

You can also select an already compiled integration suite through Maven. This is equivalent to the core suite's test execution.

```powershell
.\mvnw.cmd -P langfuse-e2e '-Dit.test=LangfuseCoreIT' failsafe:integration-test failsafe:verify
```

To see how an integration assertion works, read `nativeObservationsAndScores()`. It uses a dataset case's trace ID to poll Langfuse for the generation, parent span links, prompt version, and API scores. [LangfuseCoreIT.java](../src/test/java/com/example/evaluation/tools/LangfuseCoreIT.java)

## Commands for a running app

Start Spring separately as described in the [README](../README.md) or the [Langfuse setup guide](LOCAL-LANGFUSE.md). The CLI uses `http://127.0.0.1:8080` by default. If you start Spring on port 8081, set `$env:LAB_BASE_URL = 'http://127.0.0.1:8081'` in the PowerShell terminal running the client commands.

| Command | Purpose |
|---|---|
| `lab experiments` | Compare `reply-v1` and `reply-v2` on dataset `v1` with prompt `local:v1` |
| `lab experiments --candidate-agent omit-refund-v0 --expect-regression` | Verify the intentional completeness regression. Exit `0` here means the gate caught it. |
| `lab ci` | Run the candidate on the frozen baseline's dataset and write the CI gate result |
| `lab golden --strict` | Evaluate the 13 fixed drafts. Strict mode exits `1` on disagreements, errors, or skipped checks. |
| `lab datasets --dataset v1` | Export that dataset to `target/promptfoo-tests.json` |

`lab experiments` accepts `--dataset`, `--prompt`, and `--model` to apply the same setting to both runs. Use the dashboard or the experiment API for side-by-side runs with different prompts or models. `lab quality-gate <baseline.json> <candidate.json>` reads saved files and exits `0` for an accepted comparison or `1` for a blocked comparison. [CI candidate settings and baseline approval](../evaluation/README.md)

## Promptfoo commands

On Windows with Node 24, install the pinned CLI once in your user’s global npm directory. The lab and the tutorial can both use it.

```powershell
npm.cmd install --global --prefix "$env:APPDATA\npm" promptfoo@0.125.1
```

Run `npm ci` from the lab directory to match CI’s project-local install on any platform. `lab promptfoo` uses that copy when it exists and falls back to the global npm package.

The lab and tutorial save Promptfoo results to `%USERPROFILE%\.promptfoo\promptfoo.db` by default on Windows. One `promptfoo view` session shows both projects' evaluations. For a separate history, set `PROMPTFOO_CONFIG_DIR` before running the evaluation and viewer. The local database belongs to the user account on that laptop. Use Promptfoo export and import to carry history to another laptop. [Promptfoo CLI reference](https://www.promptfoo.dev/docs/usage/command-line/)

The evaluation commands export dataset `v1` on each run and assign unique IDs to the comparison columns.

| Command | Spring mode | What it evaluates |
|---|---|---|
| `lab promptfoo demo` | `DEMO_SCRIPTED` | Two local prompts over three cases. Expect six passing outputs. |
| `lab promptfoo regression` | `DEMO_SCRIPTED` | `reply-v1` and `omit-refund-v0` over three cases. Expect five passes, one missing-refund failure, and exit `100`. |
| `lab promptfoo models` | `OLLAMA_LIVE` | Two prompts and two Qwen generator sizes over three cases. The 12 outputs can take up to 48 model calls. |
| `lab promptfoo judge` | `OLLAMA_LIVE` | Java safety and support-path checks plus a separate Promptfoo rubric using local `qwen2.5:1.5b` |
| `lab promptfoo view` | Saved evaluations | Open the viewer address printed by the CLI. Stop the viewer with Ctrl+C. |

For the live matrices, start `lab langfuse live` after pulling both Qwen models. Run the Promptfoo command from a second terminal. The [model matrix](../promptfoo/models.yaml) specifies which installed generator models to compare. The local rubric judge can disagree with Spring's evaluators. Its extra result appears in the Promptfoo export. [Live setup](LOCAL-LANGFUSE.md#start-the-local-stack)

The YAML uses Promptfoo's built-in HTTP provider. It sends the variant and dataset identity to `POST /api/promptfoo/provider`. Java saves an execution receipt per run and case. Webhook assertions at `POST /api/promptfoo/assertions/{dimension}` match that receipt to the exact output before returning a verdict. The `responseParser: json` setting passes through the Java metadata and available usage. [Configurations](../promptfoo/) · [PromptfooController.java](../src/main/java/com/example/evaluation/ops/PromptfooController.java)

The managed-prompt integration runs two numeric Langfuse prompt versions against both the good and broken implementations. It verifies six passing outputs for good code, two deliberate failures for broken code, and four dataset-linked native experiment columns. [PromptfooRunner.java](../src/main/java/com/example/evaluation/tools/PromptfooRunner.java)

## Where results go

| Result | Generated location |
|---|---|
| Unit and integration JUnit XML | `target/surefire-reports/` and `target/failsafe-reports/` |
| Test datasets, runs, spans, and annotations | `target/verification-data/` |
| Local comparison | `reports/local-baseline.json`, `reports/local-candidate.json`, and `reports/local-comparison.json` |
| Frozen-baseline gate | `reports/local-ci-candidate.json` and `reports/local-ci-gate.json` |
| Fixed-draft evaluation | `reports/local-golden.json` |
| Promptfoo exports | `reports/local-promptfoo-*.json` and `reports/local-langfuse-promptfoo-*.json` |
| Detailed Docker checks | `reports/local-langfuse-e2e.json`, `reports/local-langfuse-live-e2e.json`, and `reports/local-langfuse-online-smoke.json` |
| Summary from a successful `lab langfuse verify` | `reports/test-summary.json` for regular JUnit and `reports/docker-langfuse-verification.json` for selected native suites |

The packaged smoke test exercises both gate outcomes. Its last `lab ci` invocation tests the deliberate rejection and writes that result to the CI filenames. Run `lab ci` against a scripted app to generate a fresh report for the default candidate.

`lab report` rebuilds the full summary from successful saved core and live reports and the regular JUnit XML. Add `--with-promptfoo` to include saved managed-Promptfoo evidence. Keep those input reports if you plan to rebuild a summary or run just the live suite. `lab diagram` redraws the [evaluator architecture image](ARCHITECTURE.png).

## API and source

Use [requests.http](../examples/requests.http) for the evaluator lessons and [ops.http](../examples/ops.http) for experiments, traffic, and review.

| Task | API or code entry point |
|---|---|
| Generate, evaluate, or run fixed drafts | `POST /api/replies`, `POST /api/evaluate`, or `POST /api/golden` in [LabController.java](../src/main/java/com/example/evaluation/LabController.java) |
| Run and compare experiments | `POST /api/ops/experiments` and `GET /api/ops/compare?baseline=…&candidate=…` in [OpsController.java](../src/main/java/com/example/evaluation/ops/OpsController.java) |
| Inspect a run or execute one case | `GET /api/ops/experiments/{id}` and `POST /api/ops/cases/{id}` |
| Send a sample request or inspect its trace | `POST /api/ops/traffic` and `GET /api/ops/traces/{id}` |
| Review, promote, or retry publishing scores | `GET /api/ops/reviews` and the `annotations`, `promote`, and `scores/sync` actions under `/api/ops/traces/{id}` |
| Read app, queue, or export status | `GET /api/ops/status` and `GET /api/ops/analytics?environment=production` |
| Command dispatch and saved-file comparison | [LabCli.java](../src/main/java/com/example/evaluation/tools/LabCli.java) and [QualityGate.java](../src/main/java/com/example/evaluation/tools/QualityGate.java) |

The evaluator is in [EvaluationPipeline.java](../src/main/java/com/example/evaluation/EvaluationPipeline.java). The offline and online orchestration starts in [EvaluationOperations.java](../src/main/java/com/example/evaluation/ops/EvaluationOperations.java).
