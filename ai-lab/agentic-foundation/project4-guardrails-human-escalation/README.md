# Project 4 — Guardrails, Workflow Enforcement & Human Escalation

A standalone learning lab for Claude Certified Architect task statements 1.4, 1.5 and 5.2, plus introductory few-shot examples from 4.2. Implements the concepts using Java 21, Spring Boot 4.2.0 and Spring AI 2.1.0. No paid model, MCP server, database or external infrastructure needed. The LLM and all payment data are simulated.

## Run

Open `pom.xml` in IntelliJ as a Maven project. Select Java 21 and Maven 3.9+.

```bash
mvn clean test
mvn clean package
mvn spring-boot:run
```

Run all 13 stages by default. Individual stage (Windows PowerShell or bash):

```bash
mvn spring-boot:run "-Dspring-boot.run.arguments=--stage=4.8"
java -jar target/project4-guardrails-human-escalation-1.0.0.jar --stage=4.5
```

## Named case: approval and resume across JVMs

The demo uses a trusted CLI, not a public API. Anyone who can execute this CLI or edit the storage is effectively an operator. The commands simulate different actors and are not real authentication. All amounts are **USD integer cents**; 25000 = $250.

```bash
java -jar target/project4-guardrails-human-escalation-1.0.0.jar --command=start --case=refund-001 --cents=25000
java -jar target/project4-guardrails-human-escalation-1.0.0.jar --command=status --case=refund-001
```

Copy the `approvalId` from the printed state, then replace `APPROVAL_ID` below. The `approve` command records a decision but does not move money. A separate command commits the fake refund.

```bash
java -jar target/project4-guardrails-human-escalation-1.0.0.jar --command=approve --case=refund-001 --approval=APPROVAL_ID
java -jar target/project4-guardrails-human-escalation-1.0.0.jar --command=resume --case=refund-001
java -jar target/project4-guardrails-human-escalation-1.0.0.jar --command=resume --case=refund-001
```

Expected: WAITING_APPROVAL -> APPROVED -> COMPLETED -> ALREADY_COMPLETED. Use `--command=deny` instead of approve to demonstrate rejection. Resume before approval yields APPROVAL_REQUIRED. Above $500 routes to ESCALATED and cannot be auto-committed. Use new case names for repeated experiments. `--data=PATH` changes the local storage directory. Default `.project4-cases` is excluded from git.

## Stage index

| Stage | Runnable implementation |
|---|---|
| 4.1 | Script ignores a prompt rule; deterministic gate blocks the request |
| 4.2 | Pre-tool callback decorator; denied request never reaches delegate |
| 4.3 | Post-tool result interception |
| 4.4 | Unix seconds and ISO timestamps; numeric/string status normalization |
| 4.5 | Wrong identity, then verified multi-turn tool sequence |
| 4.6 | $500 boundary and manual escalation |
| 4.7 | Role restrictions and scoped tool exposure; misconfiguration example |
| 4.8 | Native Spring AI confirmation; approve and deny paths |
| 4.9 | Explicit escalation criteria |
| 4.10 | Ambiguity and clarification |
| 4.11 | Few-shot system prompt plus deterministic routing |
| 4.12 | Parallel read-only concerns and structured handoff |
| 4.13 | Persistent approval checkpoint and idempotent resume |

## Files

- `GuardrailLab.java`: stage runner, scripted scenarios and native confirmation example.
- `RefundTools.java`: real annotated Java tools; injected trusted actor and case state.
- `GuardedCallback.java`: pre/post wrapper preserving tool schema and metadata.
- `ManualAgent.java`, `StubChatModel.java`: reused Project 1 loop and scripted model.
- `core/RefundPolicy.java`: domain guardrails, exact-request approval and simulated commit.
- `core/RefundCase.java`, `core/CaseStore.java`: immutable state and atomic local checkpoints.
- `core/Escalation.java`: explicit routing, normalizer and parallel investigation.
- `docs/TUTORIAL.md`: detailed walkthrough with experiments and production caveats.
- `docs/VALIDATION.md`, `docs/CORE-CHECKS.txt`: actual validation evidence.

## Tests

`mvn clean test` runs JUnit including ten test methods. On Linux/macOS/WSL/Git Bash, `bash scripts/test-core.sh` compiles and runs 44 dependency-free checks; `bash scripts/smoke-test.sh` runs the packaged app across JVMs after Maven build.

The core tests passed in the generation environment. Full Maven compilation, Spring AI integration and smoke test execution remain unverified (Maven missing, Maven Central DNS unavailable). See validation notes. This is a teaching project, not production-grade financial software.
