# Project 6 — Business Case Evaluation Workflows

A procurement decision-support lab that reviews a customer-support automation proposal against the business case and finance model. It demonstrates workflow patterns, task decomposition, evidence-backed findings, independent checks, and human-review routing. Java 21, Spring Boot 4.2.0, Spring AI 2.1.0, Maven.

The sample documents are synthetic. Model responses are fixture-driven, so the project runs without API keys, a database, or external services. Spring AI ChatClient, structured-output schema validation, and ToolCallingManager demonstrate the framework boundary; the scripted evaluator does not provide real procurement advice.

## Quick start

Open the root `pom.xml` in IntelliJ IDEA, select JDK 21, and import Maven. To run the workflow:

```shell
mvn spring-boot:run
```

Run one stage:

```shell
mvn spring-boot:run "-Dspring-boot.run.arguments=--stage=6.12 --trace"
java -jar target/project6-workflow-multipass-review-1.0.0.jar --stage=6.13
```

`--trace` prints prompts with synthetic business documents. The default stage is `all`. You can also run `Project6Application` from IntelliJ with program arguments such as `--stage=6.6 --trace`. Maven needs network access on the first dependency-resolution run.

## Scenario and sample findings

The case asks whether ClearDesk's customer-support automation proposal meets a $180,000 first-year budget and supports the stated business outcomes. Three documents are reviewed: `BusinessCase.md`, `VendorProposal.md`, and `FinanceModel.md`.

| Finding | Expected verification outcome |
|---|---|
| F-QUOTE: vendor's itemized first-year fees total $185,000, while the quote says $170,000 | REPORT |
| F-NET: the finance model reports $240,000 net benefit despite $185,000 in costs and $240,000 in gross savings | REPORT |
| F-RENEWAL: the finance model holds the subscription at $110,000, while the proposal raises renewal to $132,000 | HUMAN_REVIEW |
| F-BUDGET: itemized first-year costs exceed the $180,000 approved ceiling by $5,000 | REPORT |
| F-OUTCOME: the vendor targets 22% automation in year one, below the business case's 30% success measure | REPORT |
| F-OWNER: the candidate says no sponsor is named, but the business case names the VP of Customer Operations | DISMISSED |
| F-PRESENTATION: a wording preference without business impact | Excluded by standard criteria |

Candidate metrics compare these scripted findings with fixture labels only. They do not measure a live model or predict real procurement outcomes.

## Learning stages

| Stage | Demonstration | Main code |
|---|---|---|
| 6.1 | Augmented model vs workflow vs tool-using agent | Workflows, AgentComparison, ManualAgent |
| 6.2 | Prompt chaining | Workflows.chain |
| 6.3 | Fixed sequential business review | Workflows.sequential |
| 6.4 | Financial vs strategic routing | Workflows.routed |
| 6.5 | Parallel document review | Workflows.parallel |
| 6.6 | Adaptive document decomposition | Workflows.adaptive |
| 6.7 | Explicit business criteria and severity | Criteria.prompt |
| 6.8 | False-positive reduction | Criteria, Quality.metrics |
| 6.9 | Per-document evaluation | ReviewModel.local |
| 6.10 | Cross-document reconciliation | ReviewModel.integration |
| 6.11 | Independent fresh-context check | SpringReviewModel.verify |
| 6.12 | Multi-pass decision review | Workflows.fixed, verify |
| 6.13 | Consolidation and confidence routing | Workflows.verify, Quality |

## Architecture

| Component | Role |
|---|---|
| Domain | Business documents, evidence, findings, verdicts, and reports |
| Criteria | Business rubric plus deterministic evidence, category, and score gates |
| ReviewModel | Interface for an individual model operation |
| ScriptedModel | Deterministic procurement fixture evaluator; no actual inference |
| SpringReviewModel | Fresh ChatClient requests, JSON conversion, and schema validation |
| Workflows | Fixed, routed, parallel, and adaptive plans; consolidation and review |
| AgentComparison | Scoped, read-only business-document tools for stage 6.1 |
| ManualAgent | Bounded tool-call loop reused from Project 1 |
| Quality | Synthetic metrics and dismissed-claim pattern counts |
| ReviewLab | CLI learning stages |

The workflow reports evidence and decision risks; it does not approve purchases, replace Finance or Legal, or automatically commit funds. See [docs/TUTORIAL.md](docs/TUTORIAL.md) for the full walkthrough and limitations.
