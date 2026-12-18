# Project 3 — Detailed learning guide

## 0. Goal and architecture

This lab covers original task statements 1.7 (session resumption/forking) and single-agent 5.1 (context preservation). Multi-agent metadata, upstream outputs, and aggregated context ordering belong to Project 7. Claude SDK CLI flags are conceptual references, not actual Spring AI APIs; the equivalent is the named application session and CLI commands in this project.

| Layer | Class | Responsibility |
|---|---|---|
| Host | Project3Application | CLI orchestration, named session commands |
| Model | StubChatModel | Deterministic scripted response based on the supplied prompt only; no learned behavior |
| Framework | MemoryClients | Real ChatClient; legacy memory advisor and new native session advisors |
| Conversation | SessionService, JdbcSessionRepository | Append messages/events, reconstruct active view, compact old turns |
| Tool | BankingTools | Real @Tool callbacks, verbose versus projected data |
| Facts | CaseState.Facts | Exact BigDecimal amount, date, status, expectation, source revision and timestamp |
| Workflow | Workflow, CaseState.Issue | Deterministic per-issue state machine |
| Snapshot | CheckpointStore | Atomic file replacement; recovery after process restart |
| Source | MockBank | Synthetic read-only bank lookup and revision change |

Three distinct kinds of state: (1) raw conversation history is the full log, (2) active memory is what enters the next prompt, (3) workflow checkpoints/business facts are application data. A model can forget a conversation detail but cannot be allowed to forget a pending payment or the next workflow step. The file snapshot, not the LLM transcript, is authoritative for the lab's execution decisions. The actual upstream system remains the source of truth for banking data.

## 3.1 Stateless versus stateful interactions

Problem: A second raw ChatClient call does not automatically include the first request. `MemoryLab.stage(1)` calls the same model twice without advisors, then repeats with an in-memory native session. The scripted model searches only the current Prompt. `StubChatModel.trace` is diagnostic and never consulted by its decision function.

```java
var client = ChatClient.builder(model).build();
client.prompt().user("Remember ORD-100").call().content();
client.prompt().user("What is my reference?").call().content();
```

Expected: `Reference UNKNOWN` without memory; `Reference ORD-100` when a common session ID is passed to a memory-aware client. Use a live provider only if you want to measure real model behavior; this stub validates plumbing, not quality. Never infer that the model's parameters are updated by chat history.

## 3.2 Explicit conversation history

Problem: The API must receive enough prior messages to interpret references. Build a `List<Message>` in chronological order: first UserMessage, returned AssistantMessage, next UserMessage. `new Prompt(List.copyOf(history))` avoids mutation during the call. `ChatModel.call()` returns `ChatResponse`; extract the assistant output and append it.

Expected: the second call receives the first exchange and returns the reference. This is the mechanism memory advisors automate. For real tool calls preserve the assistant tool request and matching ToolResponseMessage; never append an orphan result or omit the call ID. Raw full history becomes expensive as it grows; do not solve this by indiscriminately deleting messages in the middle of a turn.

## 3.3 Legacy ChatMemory versus Session Memory

Legacy example in `MemoryClients.legacy`:

```java
ChatMemory memory = MessageWindowChatMemory.builder().maxMessages(6).build();
ChatClient client = ChatClient.builder(model)
    .defaultAdvisors(MessageChatMemoryAdvisor.builder(memory).build()).build();
```

The per-request key is `ChatMemory.CONVERSATION_ID`. The repository stores the bounded window; older messages may be lost. The in-memory implementation is process-local. The Spring AI 2.1 documentation deprecates this API and its JDBC repositories for removal in 3.0; new projects should prefer Session Memory.

Native example in `MemoryClients.session`:

```java
SessionService sessions = DefaultSessionService.builder()
    .sessionRepository(InMemorySessionRepository.builder().build()).build();
ChatClient client = ChatClient.builder(model)
    .defaultAdvisors(SessionAdvisors.builder(sessions).build()).build();
String answer = client.prompt().user("Remember ORD-100")
    .advisors(SessionAdvisors.session("case-abc")).call().content();
```

SessionTurnAdvisor handles whole turns and compaction. SessionMemoryAdvisor works at model-call granularity (including tool rounds), reads the active view and appends messages. SessionRepository stores events; JDBC is used for persistence in later stages. Do not confuse Spring AI sessions with HTTP Spring Session, which serves another purpose.

Stage runs both approaches and prints the result and active message count. Legacy API intentionally remains for migration education only.

## 3.4 Conversation identifiers

Problem: A global/default ID leaks context across users. Use an explicit conversation ID for every request. Stage 3.4 remembers ORD-100 in A, then asks in B and A. B must return UNKNOWN; A must return ORD-100.

A stable case ID is not necessarily a stable model context ID. A case may have several conversations over time (e.g. after invalidation). `CaseState` maintains both. Branches receive a new context ID. In production use authenticated tenant/principal authorization at the storage boundary; a UUID is not authorization. This local CLI intentionally does not implement authentication.

## 3.5 Exact case facts and multi-issue context

Problem: rolling summaries may change INR 1250.75 to approximately 1250, omit 349.20 or forget the date promised to a customer. `CaseState.Facts` uses BigDecimal, LocalDate, Instant and explicit source version. Two separate issues are stored by order ID, not merged into a single string.

| Order | Amount | Initial status | Expectation |
|---|---:|---|---|
| ORD-100 | INR 1250.75 | PENDING | Refund by 2026-11-30 |
| ORD-200 | INR 349.20 | SETTLED | Confirm settlement |

`Workflow` performs read-only LOOKUP, VALIDATE, REPORT. It saves facts immediately after lookup. `factsBlock()` formats trusted snapshot data; `MemoryClients.askCase` supplies it in the current user message every time, with a fixed system instruction that treats it as data. UNKNOWN indicates absent/stale data. Facts are never recovered by parsing a summary. This is a small teaching pattern; the prompt includes facts in the stored user message, so historical copies remain in the log. In a production advisor, inject request-only structured facts after memory reconstruction and before the model call, with a data-minimizing persistence filter or independent context projection. Explicitly reconcile current and historic values, and never use model-produced facts for authorization.

## 3.6 Conversation memory versus execution state

Problem: a conversation can contain "done" even though a task has not committed, and an assistant may issue multiple messages for one step. Use the enum `Step {LOOKUP, VALIDATE, REPORT, DONE}` and immutable Issue records. The next step is a deterministic value, not a guessed summary. Stage 3.6 executes one workflow step, performs a conversation turn, and reloads the checkpoint; it is still VALIDATE. No financial side effects are performed.

| Execution state | Invariant |
|---|---|
| LOOKUP | No facts yet |
| VALIDATE | Facts persisted, not yet validated |
| REPORT | Facts validated |
| DONE | Report committed |

## 3.7 Tool response trimming

Problem: verbose tool results inflate prompt sizes and can expose irrelevant data. `MockBank.verbose` returns 50 keys, `trim` allowlists 8. `BankingTools` exposes both tools as Spring AI `@Tool`; `ToolCallbacks.from` builds the real callbacks, and stage 3.7 compares serialized outputs. Then `ChatClient` invokes the trimmed tool through the native tool loop with session advisors. StubChatModel requests `lookup_order`, finds the correlated tool response on the next call, checks the exact amount and confirms irrelevant fields are absent. The session log is checked for a ToolResponseMessage. The model's tool choice is scripted, not an evaluation of model quality.

Do not trim IDs, error codes, units, status or provenance needed for downstream reasoning. In Project 2 a separate error contract was used: preserve it in a real projected response. JSON character lengths are illustrative, not token counts. Use provider usage or a model-appropriate tokenizer for real costs. Tool projection is performed before serialization into model context.

## 3.8 Progressive summarization and compaction

Problem: long conversations consume context; purely truncating history can lose earlier topics. Native Session Memory keeps the full event log while selecting a smaller active view. `MemoryClients.compacting` configures `TurnCountTrigger(3)` and a strategy retaining the last two turns with `ChatModelSummarizer`. The summarizing model is deliberately scripted to generalize details; it is a simulation, not an assessment of semantic summarization quality.

```java
SessionAdvisors.builder(service)
    .compaction(new TurnCountTrigger(3),
        WindowCompactionStrategy.builder().lastTurns(2)
            .summarizer(ChatModelSummarizer.builder(summarizer).build()).build())
    .build();
```

Stage generates 8 turns, compares active message count with full event count, and asks about case facts. Exact amount is still in the current prompt because it came from the independent snapshot. A full event count includes compaction events, so it is not a raw token comparison. Compaction does not delete the raw log. For production choose a token-based budget with headroom for tool schemas, tool results, output and system instructions. Whole-turn retention can exceed a configured window for an oversized newest turn. Fail safely when a single request cannot fit. Set retention policies independently; compaction is not a deletion or DLP mechanism.

## 3.9 Persistent session storage

Problem: in-memory sessions vanish on process exit. The JDBC session starter and H2 file-backed URL enable native `SessionService` autoconfiguration. `application.properties` sets schema initialization to always for the lab. Stage 3.9 saves a named case and conversation; it prints a command to read the history in a separate JVM. Use the README smoke test to verify actual framework startup and persistence.

Checkpoints use Java Properties with a schema version. `CheckpointStore.save` writes a temporary file, syncs it, then atomically replaces the old file on the same filesystem. It rejects corrupt snapshots. This is useful for a single-writer lab, not a guarantee of durability across arbitrary filesystem/power failures or concurrent writers. H2 and the checkpoint are separate stores, not a shared transaction; a failed conversational append cannot undo a committed read-only workflow step. In production prefer transactional database checkpoints, version/CAS, leases or per-case locks, migration scripts, backup and encryption.

## 3.10 Named resumption and checkpointing

Problem: restart must not repeat completed work. Start two issues, each with three stages. With budget 2, ORD-100 is at REPORT and ORD-200 at LOOKUP. `Workflow.run` loads state, refreshes stale data, then commits only unfinished steps. Run with budget 6 on resume; expected four commits, not six. A completed case yields no additional workflow commits. Stage demo reconstructs workflow and reloads from disk; the README shows separate JVM commands. Budget is an execution safety/learning limit, not a completion condition.

If a process dies before committing the current step, retry that step; if after commit, skip it. All example actions are read-only or deterministic. This is at-least-once execution of uncommitted work, not exactly-once side effects. Production payment writes need idempotency keys, authoritative operation records, reconciliation, and transactional outbox or a durable workflow engine where appropriate. Do not assume local file atomicity makes remote writes atomic.

## 3.11 Session fork

Problem: explore two alternatives without overwriting the original baseline. `CaseState.fork` copies the immutable issues, assigns a new case ID, records parent ID and creates a unique conversation context. `CheckpointStore.create` prevents reuse of a name. Parent and child are logically independent snapshots. They share immutable objects in memory only; persisted files are distinct. This lab forks the structured baseline, not the full transcript, so it deliberately omits raw conversational history and exact event-level cloning. On the child's next prompt the case facts provide its baseline; completed steps remain complete until invalidated.

Demo: parent revision 1 is PENDING; branch investigates revision 2, status REFUNDED. Parent remains unchanged. For an investigation that needs raw conversation cloning, snapshot the appropriate active view at a consistent event version and preserve tool-call pairs, provenance and lineage. Do not reuse parent message IDs in a different event log; authorize both sessions.

## 3.12 Stale context and fresh-session recovery

Problem: resuming old context can repeat an outdated conclusion after source changes. MockBank revision 2 changes only ORD-100. Workflow.refresh checks version per issue and a 24-hour TTL. It invalidates affected facts, reports and next steps, rotates the conversation ID, and persists the new snapshot. `run` reexecutes only the affected order. Unchanged ORD-200 is retained. Stage inserts OLD PENDING status into the original conversation, then verifies the fresh prompt does not contain it. Old H2 conversation remains for audit, subject to retention. No old transcript is copied into the new one.

The structured snapshot is the injected baseline. `show` and `history` are inspection commands, not fresh reads; `chat` refreshes and may respond UNKNOWN until the workflow runs. The source revision is a CLI-controlled simulation; use authoritative ETags, version fields, change notifications, or timestamps in production. A changed source must trigger targeted re-analysis rather than full rediscovery. In real applications consider changes to policies, prompts, tools and authorization too. Unavailable freshness checks should result in UNKNOWN/escalation, not silently accepted stale data. No actual external service failure is simulated here.

## Certification mapping

| Knowledge or skill | Stages |
|---|---|
| Named session resumption and persisted progress | 3.9–3.10 |
| Fork shared investigation baseline | 3.11 |
| Fresh context versus resumption, changed source targeted reanalysis | 3.12 |
| Explicit history and conversational coherence | 3.1–3.4 |
| Preserve exact numbers, dates, promises and multi-issue facts | 3.5–3.6, 3.8 |
| Trim tool response payloads | 3.7 |
| Progressive summarization risk and recovery | 3.8, 3.12 |
| Position effects in multi-agent aggregated prompts; source metadata across agents | Deferred to Project 7 |

## Exercises and production tradeoffs

1. Increase the number of irrelevant fields; measure JSON length, then use a tokenizer if available.
2. Remove the facts injection and observe that a deliberately vague summary cannot preserve exact facts. Do not rely on the stub to measure real model accuracy.
3. Resume after budget 0, 1, 2, 5 and 6. Inspect the checkpoint and verify that no committed steps rerun at the same source revision.
4. Reopen H2 in another process and inspect history. Fork a completed case and change one order's source version. Use `--source-version=2` consistently afterward.
5. Introduce a corrupt snapshot, a clock beyond TTL, or an invalid order. Observe rejection instead of silently claiming success.
6. For production replace local file snapshots with a JDBC versioned state table, add tenant authorization, implement retention and redaction, add model/token metrics, and coordinate external effects with idempotency and reconciliation.

## Official references (Spring AI 2.1)

- https://docs.spring.io/spring-ai/reference/api/session.html
- https://docs.spring.io/spring-ai/reference/api/session/chat-client.html
- https://docs.spring.io/spring-ai/reference/api/session/concepts.html
- https://docs.spring.io/spring-ai/reference/api/session/compaction.html
- https://docs.spring.io/spring-ai/reference/api/session/jdbc.html
- https://docs.spring.io/spring-ai/reference/api/chat-memory.html

Version-specific APIs were reviewed, but Maven compilation and native integration were not executed in the artifact creation environment. See VALIDATION.md.
