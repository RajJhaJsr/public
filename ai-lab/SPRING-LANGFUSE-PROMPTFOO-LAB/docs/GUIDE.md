# Follow one answer through Spring AI, Promptfoo and Langfuse

You’ll ask a fictional support assistant about an order and its refund. One prompt gives the delivery status alone. The other includes the refund status when asked. You’ll identify the failed case in Promptfoo and open the same execution in Langfuse.

## What each tool does

| Tool | Its role in this exercise |
|---|---|
| **Spring AI** | Sends the system prompt and user question to a `ChatModel`. A small Java stub plays the model and returns a predictable reply. |
| **Promptfoo** | Runs each saved question with each prompt. It checks the returned text and shows the results side by side. |
| **Langfuse** | Records each execution so you can inspect its input, output, model name and timing. |

The Spring response contains a **trace ID**. Promptfoo keeps that ID in its result, and Spring sends the same ID to Langfuse with the execution details.

```mermaid
sequenceDiagram
    participant P as Promptfoo
    participant S as Spring AI application
    participant M as Java stub
    participant L as Langfuse
    P->>S: Send prompt and question
    S->>M: Call the ChatModel
    M-->>S: Return the scripted reply
    S-->>L: Export prompt, question and reply with a trace ID
    S-->>P: Return reply and the same trace ID
    P->>P: Check the reply and show pass or fail
```
![img.png](img.png)
Start the tutorial’s Langfuse stack and Spring app. Keep Spring running in Terminal 1. [Windows setup](../README.md#run-on-windows)

## 1. See a trace before running Promptfoo

Run the request from IntelliJ’s HTTP client or use the PowerShell commands below in Terminal 2. [answer.http](../examples/answer.http)

```powershell
$example = @{
    prompt = 'Answer using the delivery status. Include refund status when asked.'
    question = 'Where is my order and what about my refund?'
} | ConvertTo-Json

$answer = Invoke-RestMethod http://127.0.0.1:8089/api/answer -Method Post -ContentType 'application/json' -Body $example
$answer | ConvertTo-Json -Depth 4
```

The response contains your answer and its trace ID.

- `output` contains “Your order is in transit. No refund request is recorded.”
- `metadata.traceId` identifies this execution in Langfuse. A repeat call creates another trace ID.

In the **Spring Langfuse Promptfoo Tutorial** project, open **Observations** and filter by **Trace ID** using `metadata.traceId` from the response. Open the `tutorial-answer` generation and verify that its system prompt, question, and reply match the request and response. The model is named `tutorial-stub`. [Tutorial observations](http://localhost:3001/project/spring-langfuse-promptfoo-tutorial/observations)

A **trace** groups the recorded work for a request. An **observation** is one step inside it. This tutorial makes one model call, so it exports one observation of type **generation**. Java uses OpenTelemetry to send it. [Langfuse’s tracing concepts](https://langfuse.com/docs/observability/data-model) and [OpenTelemetry integration](https://langfuse.com/integrations/native/opentelemetry).

## 2. Run the same questions with two prompts

Open [promptfooconfig.yaml](../promptfooconfig.yaml). `prompts` defines the two instruction variants. `providers` tells Promptfoo which HTTP endpoint to call. `tests` holds the questions and **assertions**, which check that the answer contains the required sentences. [Promptfoo’s HTTP provider](https://www.promptfoo.dev/docs/providers/http/) and [assertion reference](https://www.promptfoo.dev/docs/configuration/expected-outputs/).

Run the comparison and viewer from Terminal 2.

```powershell
.\promptfoo.cmd eval --no-cache --max-concurrency 1 -o target/promptfoo-results.json
$LASTEXITCODE
.\promptfoo.cmd view --no
```

This is an **offline evaluation** because it replays saved questions, even though Spring and Langfuse are running. `--no-cache` lets each case call Spring again and create a fresh trace. You should see four output cells.

| Question | Delivery only | Delivery and refund |
|---|---|---|
| Where is my order? | Pass | Pass |
| Where is my order and what about my refund? | **Fail** | Pass |

The failed cell still says the order is in transit. It omits the refund answer, so the refund assertion fails. The overall command returns **100** for the deliberate failure. The CLI writes its results and can display the grid despite that exit code.

The stub has one rule. It adds the refund sentence when the prompt contains `include refund status` and the question contains `refund`. You are learning the comparison flow with controlled behavior. Real prompt quality requires a real model and representative cases.

## 3. Find the failed result in Langfuse

Use another PowerShell window in the project folder or stop the Promptfoo viewer with Ctrl+C. These commands print the failed reply and its trace ID.

```powershell
$run = Get-Content target/promptfoo-results.json -Raw | ConvertFrom-Json
$failed = $run.results.results | Where-Object { $_.success -eq $false } | Select-Object -First 1
$failed.response.output
$failed.response.metadata.traceId
```

Filter **Observations** by the printed trace ID and open `tutorial-answer`. Compare its system prompt and output with the failing cell. You should see the **Delivery only** prompt text and the reply without refund status. The passing case for the same question has a separate trace ID and shows the improved prompt and the added sentence. [Tutorial observations](http://localhost:3001/project/spring-langfuse-promptfoo-tutorial/observations)

Promptfoo records the assertion verdict. Langfuse records the application’s execution. To practice scoring the reply yourself, create a Boolean score configuration in Langfuse, then use **Annotate → Add score** on the observation to mark the incomplete reply `false`. [Manual scoring in Langfuse](https://langfuse.com/docs/evaluation/evaluation-methods/scores-via-ui)

## 4. Understand the two kinds of tests

| Test | What it checks |
|---|---|
| `.\mvnw.cmd test` | [The JUnit test](../src/test/java/com/example/tutorial/StubChatModelTest.java) calls Spring AI’s `ChatClient` with both prompts and confirms the stub chooses the expected replies. |
| Promptfoo evaluation and trace lookup | Promptfoo sends real HTTP requests, checks Spring’s answers, and gives you a trace ID for each result. Finding the same input and output under that ID in Langfuse completes the end-to-end check. |

The two questions make a tiny **dataset**. The required sentences describe what to expect. To fix the failure, change the first prompt’s text to “Give a short delivery update. Include refund status when asked.” Rerun the same cases and look for four passes and exit code 0. Restore the original prompt to repeat the failure exercise.

For another exercise, compare **Prompts** and **Datasets** in Langfuse. Prompts store versioned instructions, datasets store cases with references, and scores store judgments about outputs. The tutorial uses prompt text and cases in YAML so you can read the entire test in one place. [Langfuse evaluation concepts](https://langfuse.com/docs/evaluation/core-concepts).

## If you get stuck

| Symptom | Check |
|---|---|
| Spring reports missing Langfuse keys | Run `.\langfuse.cmd` from the tutorial folder. Verify that `%USERPROFILE%\.spring-langfuse-promptfoo-tutorial\langfuse.properties` exists before restarting Spring. |
| Promptfoo cannot connect | Keep Spring running in Terminal 1. If 8089 is occupied, set `$env:TUTORIAL_PORT = '8090'` in both terminals before starting Spring and running the comparison. Adjust the sample HTTP URL too. |
| Promptfoo CLI is missing | Install the global CLI with npm, then run `.\promptfoo.cmd --version` to check it. [Windows setup](../README.md#run-on-windows) |
| You want to open an older project-local database | If you kept a `.promptfoo` folder in the tutorial, run `.\promptfoo.cmd view .promptfoo --no` from this folder. |
| A fresh answer has a trace ID but the observation is missing | Refresh after a short wait. Run `.\langfuse.cmd status` to check the web and worker services. Look for exporter errors in Terminal 1. |

Press Ctrl+C in the Spring and Promptfoo viewer terminals when you finish. Enter `Y` if Windows asks whether to terminate the batch job. Run `.\langfuse.cmd stop` from the tutorial folder to stop Langfuse.
