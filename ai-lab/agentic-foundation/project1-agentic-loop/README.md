# Project 1 — Agentic Loop & Tool Calling

A Spring AI learning lab for a fictional read-only banking customer support agent. Implements the ten stages in the supplied roadmap, mapped to Claude Certified Architect Foundations task statements 1.1 and 2.1. Each stage is independently selectable in one Maven project; no external AI account, server, API key, database, Docker or MCP is required.

## 1. Requirements and execution

- JDK 21, Maven 3.9+ (install and add to PATH, or use IntelliJ's bundled Maven).
- Spring Boot 4.2.0, Spring AI 2.1.0. First dependency download requires internet access to Maven Central.
- Import `pom.xml` as a Maven project in IntelliJ, set Project SDK to 21, and reload Maven.
- Run `Project1Application` with program argument `--stage=1.6` or `--stage=all`.

From the extracted project directory (PowerShell, CMD or Bash):

```shell
mvn clean test
mvn clean package
java -jar target/project1-agentic-loop-1.0.0.jar --stage=1.1
java -jar target/project1-agentic-loop-1.0.0.jar --stage=1.6
java -jar target/project1-agentic-loop-1.0.0.jar --stage=1.7
java -jar target/project1-agentic-loop-1.0.0.jar --stage=all
```

Or run from Maven (quotes work in PowerShell):

```shell
mvn spring-boot:run "-Dspring-boot.run.arguments=--stage=1.8"
```

No args means all stages. Invalid stage names fail with a usage message. Use `mvn -Dtest=AgentLabTest test` to run the unit tests. This project does not include Maven wrapper binaries or downloaded dependencies.

## 2. Stage map

| Stage | Demo | Start reading |
|---|---|---|
| 1.1 | Raw ChatModel and fluent ChatClient | AgentLab, StubChatModel |
| 1.2 | Fake provider implementing real ChatModel | StubChatModel, Scenarios |
| 1.3 | Register and invoke @Tool methods | BankingTools, AgentLab |
| 1.4 | Generated definitions and JSON schemas | AgentLab.printDefinitions |
| 1.5 | Simulated raw tool request, no execution | StubChatModel.tools |
| 1.6 | Manual loop using ToolCallingManager | ManualAgent.run |
| 1.7 | Native recursive ToolCallingAdvisor | AgentLab.automatic |
| 1.8 | Dependent calls vs multiple independent requests | Scenarios.sequential / multiple |
| 1.9 | Overlapping vs specific tool descriptions | AmbiguousTools, BankingTools |
| 1.10 | Completion, budgets, rejection, truncation, failure | ManualAgent, AgentLab |

Read [the full tutorial](docs/TUTORIAL.md) for a walkthrough, expected traces, exercises, production considerations and certification coverage. [Validation notes](docs/VALIDATION.md) explain what was and was not verified.

## 3. Project layout

| File | Responsibility |
|---|---|
| `pom.xml` | Version-pinned dependencies, Java 21 and executable Boot jar |
| `Project1Application.java` | Boot CLI entrypoint |
| `AgentLab.java` | Stage dispatch, explicit tool registration, manual/automatic demos |
| `StubChatModel.java` | Scripted provider and inspection of prompt/response objects |
| `Scenarios.java` | Deterministic model responses, including failure fixtures |
| `BankingTools.java` | Annotated, read-only business functions and fictional data |
| `AmbiguousTools.java` | Intentionally bad tool descriptions |
| `ManualAgent.java` | Protocol-driven execution, budgets and status reporting |
| `AgentLabTest.java` | Deterministic JUnit tests exercising the real Spring AI APIs |
| `application.properties` | No web server, console configuration |

## 4. Scope and important distinctions

The model is simulated; the Java tool execution, message objects, schema generation, manager and advisor are actual Spring AI APIs. The stub is not a language model and cannot interpret arbitrary natural language, measure tool-selection quality, or infer novel plans. Each lab uses a fresh scripted scenario and prints the actual messages it receives. The sequential scenario derives its next account ID from a prior tool result rather than hardcoding that ID. The project intentionally uses a CLI instead of a REST controller to isolate agent mechanics. No live Anthropic integration is included; a provider adapter can replace the stub later.

All bank data are synthetic. No transfer/refund/write operation is available. Prompt tracing is for learning only; never log production financial data or raw sensitive model context. This code is a teaching implementation, not a deployable banking agent. MCP, persistent memory, human confirmation and multithreading are later projects.
