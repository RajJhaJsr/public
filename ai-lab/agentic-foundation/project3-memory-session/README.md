# Project 3 — Memory, Context Engineering & Session Management

Standalone Java 21 / Spring Boot 4.2.0 / Spring AI 2.1.0 lab for a stateful banking support agent. No LLM API key, Docker, MCP server or external database is required. Maven dependencies must be downloaded on the first build. The LLM and banking data are simulated; the Spring AI advisors, local tool calls, JDBC session configuration and application checkpoint implementation are real code.

**Read [docs/TUTORIAL.md](docs/TUTORIAL.md) for all 12 stages.** See [docs/VALIDATION.md](docs/VALIDATION.md) for what was actually tested.

## Build and run (Windows, Linux or macOS)

```bash
mvn clean test
mvn clean package
java -jar target/project3-memory-session-1.0.0.jar --stage=all
java -jar target/project3-memory-session-1.0.0.jar --stage=3.8
```

Open the root `pom.xml` in IntelliJ and run `Project3Application` with program arguments `--stage=3.10` if preferred. The 12 demo stages use independent, randomly named sessions; repeated demos leave synthetic checkpoint files and H2 history in `data/`.

| Stage | Topic |
|---|---|
| 3.1 | Stateless versus stateful model interactions |
| 3.2 | Explicit conversation history |
| 3.3 | Legacy ChatMemory and native Session Memory advisors |
| 3.4 | Conversation and session isolation |
| 3.5 | Persistent case facts, multiple issues |
| 3.6 | Conversation versus execution state |
| 3.7 | Tool response projection, real Spring AI tool loop |
| 3.8 | Progressive summarization and compaction |
| 3.9 | JDBC session storage and restart |
| 3.10 | Checkpointing and named resumption |
| 3.11 | Fork structured baseline into independent branch |
| 3.12 | Revision/TTL staleness, targeted recovery, fresh context |

## Persistent workflow across separate JVMs

Run these from the project directory, one command at a time. Pick a different case name on subsequent attempts (start intentionally refuses overwrite).

```bash
java -jar target/project3-memory-session-1.0.0.jar --command=start --session=refund-001 --budget=2
java -jar target/project3-memory-session-1.0.0.jar --command=show --session=refund-001
java -jar target/project3-memory-session-1.0.0.jar --command=resume --session=refund-001 --budget=6
java -jar target/project3-memory-session-1.0.0.jar --command=history --session=refund-001
java -jar target/project3-memory-session-1.0.0.jar --command=fork --session=refund-001 --child=refund-branch
java -jar target/project3-memory-session-1.0.0.jar --command=resume --session=refund-branch --source-version=2
java -jar target/project3-memory-session-1.0.0.jar --command=show --session=refund-001
java -jar target/project3-memory-session-1.0.0.jar --command=show --session=refund-branch
java -jar target/project3-memory-session-1.0.0.jar --command=chat --session=refund-branch --source-version=2 "--question=Show case facts"
```

Expected: 2 committed steps initially, 4 remaining on resume, and only 3 steps for changed ORD-100 in the branch. ORD-200 remains intact. Parent status PENDING; branch REFUNDED. Continue using `--source-version=2` for the revised branch; the argument simulates the source's current revision, not a persisted upstream database. `--budget=0` performs freshness checks only. The default source revision is 1.

`history` prints the current active conversation without performing a refresh; `show` prints the stored checkpoint as-is, not a fresh lookup. `chat` invalidates stale facts but does not execute workflow steps. `resume` refreshes and advances the workflow. Start/resume on a complete case may append another read-only summary turn, but does not repeat completed workflow steps.

## Storage and boundaries

| Storage | Purpose |
|---|---|
| H2 `data/conversations.mv.db` | Native JDBC session event log |
| `data/checkpoints/<case>.properties` | Exact case facts and next workflow step per issue |
| InMemorySessionRepository | Independent demos and tests |

The fork copies the immutable structured case and checkpoint baseline, not the complete raw conversation transcript. A child receives a new conversation ID and injects the baseline facts in its first case prompt. Stale data causes a fresh conversation ID while preserving the old H2 session. The file store is intentionally single-writer. Run one CLI process at a time; no cross-store transaction, production authentication, encryption, or exactly-once external mutations are implemented. All data is synthetic; do not enter real banking information.

## Test without Maven

With Java 21 and Bash (Git Bash/WSL on Windows), run `bash scripts/test-core.sh`. This checks independent Java business state, snapshot round trips, pause/resume, forks, TTL and revision invalidation. It does not exercise Spring AI or H2.

After Maven build, `bash scripts/smoke-test.sh` runs a multi-process persistence and recovery smoke test.

## Important version change

Spring AI 2.1 deprecates ChatMemory and MessageChatMemoryAdvisor. Stage 3.3 teaches them for existing codebases, then uses SessionAdvisors for new implementation. This is a deliberate refinement of the original roadmap, not an additional project.
