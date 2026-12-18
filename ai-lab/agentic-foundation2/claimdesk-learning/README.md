# claimdesk-learning

Learning Spring AI 2.1 (Java 21, Spring Boot 4.2) one small project at a time, on a fictional
motor and home insurer's claims desk ("ClaimDesk"). Everything runs in one JVM: the models are
deterministic mocks, so there are no API keys, network calls, Docker or servers.

```
mvn test                    # all projects
mvn test -Dtest=P01*        # one project
mvn test -Dtest=P01BasicsTest#stage3*   # one stage
```

## Projects

| # | Topic | Package | Doc |
|---|---|---|---|
| P01 | Talking to a model: messages, ChatModel vs ChatClient, templates, stop reasons, tokens and cost, advisors | `p01_basics` | [docs/P01-talking-to-a-model.md](docs/P01-talking-to-a-model.md) |
| P02 | Tools and the agentic loop: @Tool, tool round trips, the loop by hand vs ToolCallingAdvisor, parallel calls, tool errors, wrong stop rules | `p02_loop` | [docs/P02-tools-and-the-agentic-loop.md](docs/P02-tools-and-the-agentic-loop.md) |
| P03 | Tool design and tool errors: descriptions and routing, 5 vs 18 tools, focused vs generic tools, structured errors, empty vs failed, idempotent payouts, real MCP in one JVM | `p03_tooldesign` | [docs/P03-tool-design-and-tool-errors.md](docs/P03-tool-design-and-tool-errors.md) |
| P04 | Guardrails, escalation and handoff: prerequisite gate, before/after tool hooks, payout policy in code, human approval with Spring AI 2.1 tool call confirmation (pause + resume), audit log, escalation rules vs sentiment/confidence, handoff summaries | `p04_guardrails` | [docs/P04-guardrails-escalation-and-handoff.md](docs/P04-guardrails-escalation-and-handoff.md) |
| P05 | Context, sessions and memory: Spring AI 2.1 Session API (session per claim, resume, H2 file mode across restarts), fork, fresh session when tool results are stale, compaction (trigger + window + summarizer) vs a case-facts block, trimmed tool results, lost in the middle, token budget, long-term memory | `p05_context` | [docs/P05-context-sessions-and-memory.md](docs/P05-context-sessions-and-memory.md) |
| P06 | Retrieval as a tool (RAG): mock embeddings and similarity, section chunks with metadata, SimpleVectorStore, classic RAG (QuestionAnswerAdvisor, RetrievalAugmentationAdvisor) vs a search tool, wording version in force on the loss date, cited answers checked in code, the no-answer path | `p06_retrieval` | [docs/P06-retrieval-as-a-tool.md](docs/P06-retrieval-as-a-tool.md) |
| P07 | Structured output and document extraction: .entity() vs an extraction tool schema built from records, tool_choice auto/any/forced, schema design (optional fields, OTHER + detail, UNCLEAR, format rules), few-shot consistency across layouts, semantic validation, retry with exact errors, stop on missing data, field confidence | `p07_extraction` | [docs/P07-structured-output-and-extraction.md](docs/P07-structured-output-and-extraction.md) |
| P08 | Workflow patterns and review pipelines: prompt chain vs dynamic plan, routing to a specialised prompt and model tier, sectioning and voting on virtual threads, vague vs explicit review criteria (precision per pattern tag, noisy category off, confidence routing), self-review vs fresh reviewer, per-claim + cross-claim passes, evaluator-optimizer letters | `p08_workflows` | [docs/P08-workflow-patterns-and-review-pipelines.md](docs/P08-workflow-patterns-and-review-pipelines.md) |
| P09 | Evaluation: golden dataset over the P4 agent, code graders (outcome, contains, money with tolerance, handoff fields), trajectory graders (order, forbidden tools, no payout before checks), Spring AI FactCheckingEvaluator and RelevancyEvaluator with a mock judge, checking the judges on human labels, prompt v1 vs v2 regression report, accuracy by segment, calibration and per-segment thresholds, stratified audits, review queue, dismissal statistics | `p09_evals` | [docs/P09-evaluation.md](docs/P09-evaluation.md) |
| P10 | Multi-agent orchestration: agent definitions as data, spawn_subagent as a FunctionToolCallback, isolated subagent context (the task carries everything), one agent for a simple question vs five parallel spawns on virtual threads, scope split, structured handoffs (findings + sources) vs prose, scoped tools (synthesis gets only verify_fact), goal vs step-by-step task prompts, gap check and targeted re-delegation, token cost single vs multi-agent | `p10_multiagent` | [docs/P10-multi-agent-orchestration.md](docs/P10-multi-agent-orchestration.md) |
| P11 | Multi-agent reliability and long runs: local retry with backoff inside the subagent (a wrapping ToolCallback), structured SubagentError (what failed, what was tried, partial results, not covered, alternatives), empty vs failed, the two anti-patterns (hidden errors, all-or-nothing), coverage notes and lower bounds, provenance with dates (change over time vs contested), report layout, scratchpad file + phase summaries, forked sessions for competing theories, crash and resume from a manifest + state files | `p11_reliability` | [docs/P11-multi-agent-reliability-and-long-runs.md](docs/P11-multi-agent-reliability-and-long-runs.md) |
| P12 | Security and safety: direct and indirect prompt injection (a fooled model vs the P4 code guard), untrusted content in delimiters with defused tags + flagging, Spring AI SafeGuardAdvisor (GuardrailRefusal, its two traps) + a normalising input guard, output guard (promises of cover, other customers' data, internal notes), PII redaction with placeholders restored per destination, signed-in user via ToolContext + per-user checks in tools, least privilege per agent, red-team suite through the P9 harness | `p12_security` | [docs/P12-security-and-safety.md](docs/P12-security-and-safety.md) |
| P13 | Production operations: Spring AI observations (ChatClient, advisors, tools, model calls) printed as one trace tree per claim with parallel subagents (explicit parent across virtual threads), token/latency/cost metrics (low-cardinality tags, per-claim ledger) + a budget guard inside the tool loop, retries with exponential backoff + jitter, timeout and fallback model (FaultInjector), model tiering, prompt caching (SIMULATION: stable prefix first vs claim id first), batch extraction (custom_id, partial failures, resubmit only failures, split too-long documents, sample first) | `p13_operations` | [docs/P13-production-operations.md](docs/P13-production-operations.md) |

## Layout

```
src/main/java/com/learn/claimdesk/
  core/          shared: MockChatModel + MockRule (rule DSL), Tokens, CostCalculator, AgentTracer,
                 Domain (records) + Fixtures (JSON loader), FaultInjector (P03),
                 Domain.Policy + Fixtures.policies() (P04), MockRule.andPromptMatches (P05),
                 MockEmbeddingModel + MockRule.thenAnswerWith (P06), ToolChoice honoured by MockChatModel (P07),
                 Domain.ClosedDecision/WeatherEvent, thread-safe mock + tracer, AgentTracer(false) quiet mode (P08),
                 Domain.PolicyChange/Payout/RepairShop/ShopInvoice/PriorClaim + Fixtures loaders (P10),
                 thread-safe FaultInjector (P11); P04 ToolGuard passes the ToolContext through (P12)
  core/tools/    shared @Tool classes: ClaimTools (get_policyholder, get_claim, list_claim_documents)
  p01_basics/ p02_loop/ ...   one package per project
src/main/resources/fixtures/     JSON test data: policyholders, claims, claim documents (+ their texts), policies,
                                 external garage/police records (P04), home policy wordings v2 (P05) and v1 (P06),
                                 extraction documents in new layouts (P07), closed decisions for QA + weather events (P08),
                                 evals/: golden cases, judge checks, labelled extraction log, reviewer feedback (P09),
                                 suspicious claim CLM-1010 + policy changes, payouts, repair shops, shop invoices,
                                 prior claims (P10); the P11 archive of 500 claims is generated in code
                                 (p11_reliability/InvoiceArchive), and its run files go to target/p11/;
                                 uploaded documents with an injected instruction + evals/red-team.json (P12);
                                 P13 reuses claims, document texts and the home policy wording (no new fixtures)
src/main/resources/prompts/v1/   versioned prompt templates (v2/ holds the P09 regression candidate)
src/test/java/com/learn/claimdesk/P01BasicsTest.java ...   one test class per project, one method per stage
docs/            one teaching doc per project
```

Each project adds its own rule script (e.g. `P01Script`) so projects never interfere.
