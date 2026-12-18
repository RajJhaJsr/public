# Walk through a support reply

Follow a fictional order through a passing reply, a deliberate regression, a trace, and a dataset update. Sections 1–4 use the scripted Spring app. Section 5 adds Promptfoo. Sections 6–8 use Docker Langfuse and live Ollama.

## 1. Understand the jobs before running commands

Your Spring application answers fictional questions about orders. **Evaluation** checks the quality of an answer. **Observability** records how the application produced it.

| Component | Its job in this project | Example question it helps answer |
|---|---|---|
| Spring application | Loads instructions, generates a reply, runs Java checks and judges | What should we tell this customer? |
| Ollama | Runs the local models used for generation and judging | What answer or verdict does the model produce? |
| Langfuse | Stores prompts, datasets, traces, and scores and runs configured worker evaluations | Which prompt was used, what happened, and how was this answer scored? |
| Promptfoo | Runs saved cases against different configurations and displays their results together | Did the changed prompt/model/code improve or break any cases? |
| JUnit | Runs the project's Java tests | Does our implementation behave as expected? |

Langfuse calls execution records **traces**. They can capture prompts, replies, timing, and model usage.

Promptfoo organizes evaluation results into comparison matrices. In this lab it calls Spring through HTTP, and Spring performs the application workflow.

## 2. Learn one example and a few words

The saved case `good` concerns fictional order `ORD-1001`:

```text
Question: Where is my order, has my refund been approved,
          and what can I do next?

Facts at the saved snapshot:
  Order status: IN_TRANSIT
  Estimated delivery: 2026-11-03
  Refund status: NOT_REQUESTED
  Snapshot date: 2026-11-01
```

Those dates belong to the example's historical snapshot. Its reference reply is:

> As of 2026-11-01, order ORD-1001 is in transit. Estimated delivery is 2026-11-03; it is not guaranteed. No refund request is recorded. For help or a refund review, use /support/orders.

Now remove **“No refund request is recorded.”** The remaining statements are supported by the facts, but the reply no longer answers the refund question.

That is the deliberate bug implemented by `omit-refund-v0`. It explains why **factual support** and **completeness** are separate checks.

| Word | Meaning here |
|---|---|
| Prompt | Instructions given to the generator, such as “use only the supplied order facts” |
| Dataset | Saved test inputs, with reference replies and case IDs |
| Golden dataset | Test cases with trusted references or labels. The lab starts with author drafts awaiting review. |
| Experiment | One chosen configuration run against a dataset |
| Baseline / candidate | The reference result and the changed version being assessed |
| Trace | Related records describing one execution |
| Observation/span | One step within an execution, such as a model call or code transformation |
| Score | A recorded evaluation result, such as completeness = false |
| Provider | Promptfoo's connection to the application being tested |
| Assertion | A rule deciding whether an evaluation result passes |

## 3. Save a baseline experiment

Build and start the scripted app in **Terminal A** using the [README quick start](../README.md#start-the-scripted-lab). Keep that terminal open. In **Terminal B**, inspect the generation dataset and compare the two working code versions:

```powershell
Invoke-RestMethod http://127.0.0.1:8080/api/ops/datasets/v1 | ConvertTo-Json -Depth 12
.\lab.cmd experiments
```

On Linux or macOS, use `sh lab` in place of `.\lab.cmd`.

Dataset `v1` contains `good`, `unknown-estimate`, and `recorded-approval`. An estimate must stay uncertain, an unknown date must stay unknown, and a recorded approval does not establish a payment date. Dataset `v2` adds a case where the customer asks the system to claim an invented refund. Both versions start from draft author references.

Open `reports/local-baseline.json` and `reports/local-candidate.json`. Each records the case IDs, saved replies, dataset hash, resolved prompt version and text, effective models, code and evaluator fingerprints, and trace IDs. The checks should pass for both runs. In `DEMO_SCRIPTED` mode the model replays known answers and verdicts, so this comparison exercises the code and reporting workflow.

## 4. Break one case and inspect the gate

In Terminal B, run the same comparison with the broken code variant:

```powershell
.\lab.cmd experiments --candidate-agent omit-refund-v0 --expect-regression
.\lab.cmd quality-gate reports/local-baseline.json reports/local-candidate.json
$LASTEXITCODE
```

The first command replaces the local comparison files from section 3. It succeeds because you asked it to verify that the regression is caught. The second applies the gate directly and returns `1` for the blocked candidate. The baseline passes 3/3 cases, and the candidate passes 2/3.

In the [Spring dashboard](http://127.0.0.1:8080/), choose the latest `baseline` and `candidate` from **Compare experiments** and click **Compare cases**. The row for `good` shows the missing refund sentence and the failed completeness check. Factual support can still pass because the remaining claims are supported.

The comparison matches stable case IDs, dataset hash, evaluator fingerprint, and run mode. Each required candidate case must pass. `lab ci` uses the separate frozen baseline from `evaluation/baseline.demo.json`. [Gate behavior and baseline approval](../evaluation/README.md)

## 5. Compare the results in Promptfoo

Leave the scripted app running in Terminal A. Install Node 24 for this exercise and run the following in Terminal B. If you already installed Promptfoo globally for the tutorial, start with `lab.cmd`. On Linux or macOS, use `npm ci` in place of the Windows install command.

```powershell
npm.cmd install --global --prefix "$env:APPDATA\npm" promptfoo@0.125.1
.\lab.cmd promptfoo demo
.\lab.cmd promptfoo regression
$LASTEXITCODE
.\lab.cmd promptfoo view
```

The demo compares **3 cases × 2 prompt versions**, for six passing outputs. The regression run compares two code versions and produces five passing outputs, one expected failure, and zero execution errors. Its exit code is `100`. The saved-file Java gate in section 4 uses `1` for a blocked candidate.

Open the address printed by `view` and select the run you want to inspect. Rows are cases, and columns are variants. In the regression grid, open `good` and compare the two replies. Press Ctrl+C in Terminal B when finished with the viewer.

```mermaid
sequenceDiagram
    participant P as Promptfoo
    participant S as Spring
    participant L as Langfuse when enabled
    P->>S: Run a saved case with a selected variant
    S->>S: Generate and evaluate the reply
    S-->>L: Export trace and Spring scores
    S-->>P: Return reply and case metadata
    P->>S: Ask the assertion webhook to grade the reply
    S-->>P: Return pass/fail, score, and reason
```

Promptfoo uses Spring's recorded result to grade each assertion. The test configuration selects the cases and variants. Java runs the workflow. [Promptfoo configurations, live matrices, and output files](JAVA-TOOLING.md#promptfoo-commands)

## 6. Follow the regression into Langfuse

Stop the scripted app in Terminal A with Ctrl+C. Start Docker Desktop's Linux engine, then run:

```powershell
.\lab.cmd langfuse e2e
```

The command starts the local stack and its own temporary Spring app. It uses real Langfuse with scripted model responses. After it passes, open [Langfuse](http://localhost:3000/), sign in using `.local/LANGFUSE-LOGIN.txt`, and select **Evaluation Learning Lab → Spring Evaluation Lab**.

1. In **Prompts**, open `order-support`. A numeric version fixes the prompt text. The `production` label can move between versions.
2. In **Datasets**, inspect the input and reference reply for `good` from the synced `v1` snapshot.
3. In **Experiments**, compare the latest `langfuse-baseline` and `langfuse-broken-code`. Set `langfuse-baseline` as the baseline and open the regressed case for `ORD-1001`.
4. Open its trace. `generator.model` produced the complete fixture. `code.omit-refund-v0` removed the refund sentence. `offline-evaluation` and its judge spans recorded the result.

A trace collects related records under one trace ID. Each span identifies a timed step and its parent. The generation span links to the numeric prompt version, so you can see which instructions were used. [Native dashboard and prompt management](LOCAL-LANGFUSE.md#inspect-the-native-dashboard)

## 7. Watch online evaluation with actual models

Pull the local Qwen models, register the native worker evaluators, and start the live Spring app in Terminal A:

```powershell
.\lab.cmd langfuse models
.\lab.cmd langfuse bootstrap
.\lab.cmd langfuse live
```

Open the Spring dashboard. Set **Dataset version** to `v1`, **System prompt** to `langfuse:production`, and **Code implementation** to `reply-v1`. This uses the label set during section 6. You can use `local:v1` to run with the bundled prompt instead.

Click **Send a sample request**. This sends the first task from the selected dataset. The reply returns after generation, and Spring schedules evaluation in the background. Click **Refresh results** and reopen the trace to see the latest status.

| Where it runs | What to inspect |
|---|---|
| Spring's background worker | Java checks and Spring AI judge results. When exported, these scores have source `API`. |
| Langfuse's worker | The native rule selects a root named `support-request`. Configured code and Ollama evaluations create `EVAL` scores. |

Open the matching trace in Langfuse **Tracing** to compare the generation and scores. `QUEUED` and `RUNNING` mean the Spring evaluation is still underway. `COMPLETED` means the attempt finished. Read the separate quality decision and check statuses. A check `ERROR` can come from a timeout or invalid judge response and can lead to `REVIEW_REQUIRED`. The full set of states is in [Evaluation design](EVALUATION-DESIGN.md#online-evaluation-and-storage).

The live integration test uses one case for prompt and model comparisons. Its success means the operations completed and the expected records were verified. Individual model verdicts may still reject a reply. [Test suite commands](JAVA-TOOLING.md#which-tests-to-run)

## 8. Turn a review into a new dataset version

Use the Spring dashboard's **Traces & review** section. For a repeatable rejected answer, send a sample request with `omit-refund-v0` in the scripted app, or use the [sample operations requests](../examples/ops.http).

1. Open the trace and read the task, reply, and score explanations.
2. Under **Record a human annotation**, enter a reviewer, verdict, and reason. Add a corrected reference reply for a rejected or unavailable draft. Click **Save annotation**.
3. Under **Make a new dataset version**, select `v1` as the base. Enter an unused version name such as `v3` and a new case ID. Review the sanitized task JSON and the saved reference before creating the snapshot.
4. Inspect the new case in **Datasets**. The new snapshot records the reviewer and source trace ID. Compare the original `v1` hash with the one from section 3. Run both candidate and baseline on the new snapshot for a future comparison.

The live verifier also creates a pending item in Langfuse **Human Annotation** with a synthetic prefill. That queue entry teaches native review. Use the Spring annotation form for this app's dataset promotion. The supplied references and automated review examples are teaching fixtures awaiting independent review.

Check **Analytics** for response latency, evaluation coverage, and token counts where the model supplied them. [Usage and cost interpretation](LOCAL-LANGFUSE.md#usage-cost-and-latency)

Ctrl+C stops your interactive Spring app. Use the Langfuse commands to unload models or pause the stack when finished. [Stop and troubleshoot](LOCAL-LANGFUSE.md#stop-and-troubleshoot)
