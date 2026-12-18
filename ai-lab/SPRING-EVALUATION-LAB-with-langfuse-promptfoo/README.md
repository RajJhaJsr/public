# Spring AI evaluation and observability lab

This Java lab drafts fictional order-support replies from a supplied order snapshot. Spring AI checks relevance and factual support. A separate rubric checks completeness and safety. The dashboard lets you compare runs, inspect traces, and turn a reviewed reply into a new test case. Promptfoo adds comparison grids, and Langfuse stores managed prompts, experiments, traces, and scores.

## Start the scripted lab

Use **JDK 17 or later** and run these commands from the project directory. The Maven wrapper downloads Maven and dependencies on the first build. The build runs the regular JUnit tests and packages the Spring app and the Lab CLI.

**Windows PowerShell**

```powershell
.\mvnw.cmd verify
java -jar target/spring-evaluation-lab-1.0.0.jar
```

**Linux or macOS**

```bash
sh mvnw verify
java -jar target/spring-evaluation-lab-1.0.0.jar
```

Open [the Spring dashboard](http://127.0.0.1:8080/). The default `DEMO_SCRIPTED` mode replays bundled replies and judge verdicts. This first run needs only Java. Use live Ollama and reviewed labels to measure model quality.

To see a failed check, open [examples/requests.http](examples/requests.http) in IntelliJ and run the `good` and `missing-refund` lessons. In PowerShell, you can run the second lesson with:

```powershell
Invoke-RestMethod -Method Post http://127.0.0.1:8080/api/lessons/missing-refund |
  ConvertTo-Json -Depth 12
```

Look at `checks.completeness` and `decision`. The reply omits the refund status, so completeness fails. The lab evaluates drafts for fictional orders.

## Choose a guide

| I want to… | Open |
|---|---|
| Follow one case through a regression, Promptfoo, Langfuse, and review | [Beginner walkthrough](docs/BEGINNER-GUIDE.md) |
| Understand Spring AI evaluators or try standalone Ollama | [Spring AI learning guide](docs/LEARNING-GUIDE.md) |
| Look up a command, run the test suites, or find their reports | [Commands, tests, and reports](docs/JAVA-TOOLING.md) |
| Start Docker Langfuse, manage prompts, or connect another project | [Langfuse setup and operations](docs/LOCAL-LANGFUSE.md) |
| Understand the datasets, decisions, and metrics | [Evaluation design](docs/EVALUATION-DESIGN.md) |
| Understand or update the frozen CI baseline | [Baseline approval](evaluation/README.md) |

Use **Node 24** for the Promptfoo CLI. [Promptfoo installation and reuse](docs/JAVA-TOOLING.md#promptfoo-commands)

Use Docker with its Linux engine for the bundled Langfuse and Ollama stack. [Dependency versions and upstream references](docs/REFERENCES.md)

## Project layout

| Where | What you will find |
|---|---|
| [src/](src/) | Spring application, dashboard, bundled cases, and JUnit tests |
| [docs/](docs/), [examples/](examples/) | Guides and requests for IntelliJ's HTTP Client |
| [evaluation/](evaluation/), [.github/](.github/) | Frozen baseline, approval notes, and CI workflow |
| [infra/](infra/), [promptfoo/](promptfoo/) | Docker stack, native evaluator definitions, and Promptfoo configurations |
| `target/` | Generated JARs, JUnit XML, and test traces. Maven `clean` resets this folder. |
| `reports/` | Generated JSON results for comparisons, Promptfoo, and verification |
| `lab-data/`, `.local/` | Interactive data and local Langfuse settings. The app creates its data store at startup. |
| `node_modules/` | Optional project-local Promptfoo installation from `npm ci` |

Look in `reports/test-summary.json` for the regular JUnit summary and `reports/docker-langfuse-verification.json` for the consolidated native verification. `lab langfuse verify` generates both. [Report locations and commands](docs/JAVA-TOOLING.md#where-results-go)
