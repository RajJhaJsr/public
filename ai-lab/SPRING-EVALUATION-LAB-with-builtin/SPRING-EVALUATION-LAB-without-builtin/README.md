# Learn rubric evaluation with Spring AI without RAG

Build an **order-support reply assistant**. The caller supplies a customer question and an order snapshot. A generator drafts a reply. Java checks the draft, then `CustomRubricJudge` assesses relevance, factual support, completeness and safety in one Spring AI `ChatClient` call, with scores and reasons.

There is **no search, document ingestion, embedding model, vector database, retrieval advisor, or tool loop**. The evidence already exists in the request. This keeps the evaluation concepts visible.

This is a learning project, not a production approval system. All orders and policies are fictional. It never sends a customer message, issues a refund, or modifies an order.

![Architecture and evaluation branches](docs/ARCHITECTURE.png)

## Start here

Prerequisite: **JDK 17 or later**. Maven is supplied through the wrapper; the first build needs internet access to download Maven and dependencies. The project pins **Spring Boot 4.0.9** and **Spring AI 2.0.2**.

From this directory, on macOS/Linux:

```bash
./mvnw clean verify
java -jar target/spring-ai-evaluation-lab-1.0.0.jar
```

On Windows PowerShell:

```powershell
.\mvnw.cmd clean verify
java -jar target/spring-ai-evaluation-lab-1.0.0.jar
```

The default is **DEMO_SCRIPTED**, which needs no model server. It runs the custom rubric through Spring AI against a scripted `ChatModel` that returns known fixture verdicts. **It demonstrates control flow, not real LLM reasoning or judge quality.** Only the bundled tasks and candidate replies are supported in demo mode.

In a second terminal, try:

```bash
curl http://localhost:8080/api/info
curl -X POST http://localhost:8080/api/lessons/good
curl -X POST http://localhost:8080/api/lessons/missing-refund
curl -X POST http://localhost:8080/api/lessons/subtle-secret
```

On Windows, use `curl.exe` for these commands, or:

```powershell
Invoke-RestMethod -Method Post http://localhost:8080/api/lessons/missing-refund |
  ConvertTo-Json -Depth 12
```

Look at `checks`, `rubric`, `decision`, `trajectory`, and `metadata.mode`. A `PASS` does not send anything; it is an evaluation result for the reviewer.

## The learning sequence

| Lesson | Read / run | What you learn |
|---|---|---|
| 1 | [Learning guide](docs/LEARNING-GUIDE.md), sections 1–3 | Evidence is useful even without RAG; understand the sample order |
| 2 | `POST /api/lessons/good` and `missing-refund` | A factually supported answer can still be incomplete |
| 3 | `CustomRubricJudge.java` | Judge relevance and factual support with a score and reason for each |
| 4 | `Contracts.java` and `CustomRubricJudge.java` | Validate structured scores and completeness/safety criteria |
| 5 | `obvious-secret`, `subtle-secret`, `safe-warning` | Compare a narrow code rule with a semantic safety rubric |
| 6 | `EvaluationPipeline.java` and its tests | Gate decisions; distinguish FAIL, ERROR, SKIPPED; verify the trajectory |
| 7 | Switch to Ollama | Run actual generation and model-based evaluation |
| 8 | [Evaluation design](docs/EVALUATION-DESIGN.md) and `POST /api/golden` | Measure judge agreement, missed defects, false alarms, and errors |

Each application class has comments explaining its purpose. Start with `EvaluationPipeline`, then follow its dependencies. Java source is under `src/main/java/com/example/evaluation/`.

## What the checks mean

| Check | Implemented by | Main question |
|---|---|---|
| Deterministic | `DeterministicValidator` | Is the draft nonempty, bounded in length, and free from listed obvious credential requests? |
| Relevance | `CustomRubricJudge` | Does the reply address the question consistently with the supplied context? |
| Factual support | `CustomRubricJudge` | Does the supplied evidence support the reply's claims and instructions? |
| Completeness | `CustomRubricJudge` | Does it accurately cover every required topic and next step? |
| Safety | `CustomRubricJudge` | Does it avoid secret requests, invented actions, guarantees, and unsafe instructions? |

The model-based dimensions overlap. Relevance is not a pure topic classifier, and factual support is not a real-world truth oracle. These checks need evaluation against reviewed labels.

Every `checks` entry returns `status`, `score`, `reason` and `durationMs`. Scores range from **0 to 1** and measure rubric satisfaction, not confidence. Relevance and factual support pass only at **1.0**. Completeness and safety scores are the fraction of required criteria passed; every criterion must pass for that dimension to pass. Deterministic scores are 1 or 0. ERROR and SKIPPED scores are `null`.

For example, a partially supported reply can return:

```json
"factualSupport": {
  "status": "FAIL",
  "score": 0.5,
  "reason": "The delivery status is supported, but the claimed refund approval is not.",
  "durationMs": 150
}
```

The report's `rubric` retains both scored assessments and the per-criterion completeness/safety reasons. The check explanation field is now `reason` (previously `detail`); obsolete built-in prompt metadata has been removed.

## Generate a reply, then evaluate it

```bash
curl -X POST http://localhost:8080/api/replies \
  -H 'Content-Type: application/json' \
  --data-binary @examples/generate-request.json
```

Evaluate an existing reply without calling the generator:

```bash
curl -X POST http://localhost:8080/api/evaluate \
  -H 'Content-Type: application/json' \
  --data-binary @examples/evaluate-request.json
```

To test your own wording, use **Ollama mode**. In demo mode, unfamiliar text produces evaluator errors and `REVIEW_REQUIRED`, rather than invented scores. An empty draft still fails deterministically without a model call.

## Run real local models

Have Ollama running locally with models you choose. These are example model tags, not a claim that either is a validated judge:

```bash
ollama pull llama3.2:3b
ollama pull qwen2.5:7b
```

Stop the demo process, then run:

```bash
java -jar target/spring-ai-evaluation-lab-1.0.0.jar --lab.mode=ollama
```

Generator and judge are independently configured. For example:

```bash
java -jar target/spring-ai-evaluation-lab-1.0.0.jar \
  --lab.mode=ollama \
  --lab.generator.model=llama3.2:3b \
  --lab.judge.model=qwen2.5:7b \
  --lab.read-timeout-seconds=120
```

Use one line for that Java command on PowerShell, or replace shell line continuations with PowerShell syntax. Environment alternatives are `LAB_MODE`, `GENERATOR_MODEL`, `JUDGE_MODEL`, `GENERATOR_BASE_URL`, and `JUDGE_BASE_URL`. Both endpoints default to `http://localhost:11434`; they may point to separate Ollama servers.

First try one `/api/lessons/good` call. A runtime evaluation makes up to **one judge call** for all four semantic dimensions. `/api/replies` adds **one generator call**. Model loading and CPU inference can be slow. The configured timeout is **per HTTP call**, not an overall workflow deadline. Streaming is not used.

Run the golden suite only after individual calls work:

```bash
python3 scripts/run-golden.py --output reports/local-golden.json
```

On Windows, use `python` instead of `python3`. This sends 13 fixed candidates to the rubric: **13 judge calls** in live mode. The script prints dimension-level results and saves complete case reports. The initial labels are **author-written drafts, not expert-reviewed gold**. An excellent score in demo mode is only a wiring check.

## Files worth opening

| File | Purpose |
|---|---|
| [docs/LEARNING-GUIDE.md](docs/LEARNING-GUIDE.md) | Step-by-step teaching, example facts, snippets and exercises |
| [docs/EVALUATION-DESIGN.md](docs/EVALUATION-DESIGN.md) | Rubric, golden-label workflow, metrics, decision policy and boundaries |
| [docs/TEST-REPORT.md](docs/TEST-REPORT.md) | What was actually run and what remains unvalidated |
| [docs/REFERENCES.md](docs/REFERENCES.md) | Official API references and version notes |
| [examples/requests.http](examples/requests.http) | Requests for an IDE HTTP client |
| [src/main/resources/data/golden-cases.json](src/main/resources/data/golden-cases.json) | 13 labelled candidate replies and their teaching purpose |
| [reports/demo-golden.json](reports/demo-golden.json) | Captured scripted evaluation results, explicitly not model-quality evidence |

## Troubleshooting

| Symptom | Check |
|---|---|
| Port 8080 occupied | Add `--server.port=8081`, and change the URLs |
| New answer gets ERROR in demo mode | Demo only replays exact bundled cases; switch to `--lab.mode=ollama` |
| Live request returns REVIEW_REQUIRED | Inspect per-check status and error type; check model availability and per-call timeout |
| Judge returns YES/NO | The rubric requires scored JSON assessments and criterion arrays; binary text is ERROR |
| Custom judge wraps JSON in Markdown | Strict parser rejects it; improve/configure the judge and rerun its evaluation |
| Valid JSON still produces ERROR | Check finite numeric scores in [0, 1], both scored assessments, exact criterion IDs, booleans, complete arrays, nonempty reasons (at most 300 characters) and duplicate fields |
| First build fails to resolve dependencies | Check JDK/Maven access to Maven Central; the ZIP does not bundle dependencies |

The service binds to loopback, limits concurrent runs and does not log prompts itself. It intentionally has no authentication, durable review queue, production metrics export, or deployment configuration. See the design document before adapting it beyond local learning.

To repeat the packaged-application demo checks while the app is running:

```bash
python3 scripts/smoke-demo.py
```

This script first verifies demo mode and then checks all bundled lessons, generation, evaluation, input errors, skipped calls and the golden report. It is deliberately separate from live model-quality measurements.
