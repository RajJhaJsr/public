# Project 5 — Prompt Engineering, Structured Output, Validation & Human Review

Standalone Spring AI learning application for invoice processing. Covers 5.1–5.26 of the agreed roadmap; certification statements 4.2, 4.3, 4.4, 5.5 and tool-choice portions of 2.3. Java 21, Spring Boot 4.2.0, Spring AI 2.1.0. All document inputs and model responses are synthetic. No API key, external service, database, OCR or prior project required. Anthropic dependency is used only for real option objects, not network calls.

## Run (Windows / IntelliJ / Linux)

Import root `pom.xml` as Maven project, choose JDK 21. With Maven and internet access:

```bash
mvn clean test
mvn clean package
java -jar target/project5-structured-extraction-1.0.0.jar --stage=all
```

Run just one stage:

```bash
mvn spring-boot:run "-Dspring-boot.run.arguments=--stage=5.13"
java -jar target/project5-structured-extraction-1.0.0.jar --stage=5.15
java -jar target/project5-structured-extraction-1.0.0.jar --stage=5.22
```

In IntelliJ run `Project5Application` with program argument `--stage=5.11` (or `--stage=all`, the default).

Core logic can be compiled and tested with only a JDK, no Maven:

```bash
bash scripts/test-core.sh
```

Windows PowerShell equivalent:

```powershell
New-Item -ItemType Directory -Force target/core-checks
javac --release 21 -d target/core-checks (Get-ChildItem src/main/java/com/example/invoice/core/*.java).FullName src/test/java/com/example/invoice/CoreChecks.java
java -cp target/core-checks com.example.invoice.CoreChecks
```

## Reading order

- `docs/TUTORIAL.md` — 26-stage conceptual and code walkthrough.
- `ExtractionLab.java` — all stage entry points.
- `Prompts.java`, `StubChatModel.java`, `ExtractionTools.java` — Spring AI adapters.
- `core/Invoice.java`, `Validation.java`, `CorrectionLoop.java` — domain logic.
- `core/Quality.java` — calibration, thresholds, sampling, review routing and monitoring.
- `core/FeedbackLog.java` — TSV audit feedback demonstration.
- `data/calibration.csv`, `data/evaluation.csv` — exact exported synthetic observations (1200 field rows each); runtime regenerates same values deterministically.
- `docs/VALIDATION.md`, `docs/CORE-CHECKS.txt` — actual checks and limitations.

The 40 dependency-free checks passed. Full Maven compilation and Spring integration tests have not run here (Maven absent and Maven Central DNS unavailable). Run `mvn clean test` before relying on the full application. No real LLM accuracy, native provider schema enforcement, or production human approval is claimed.
