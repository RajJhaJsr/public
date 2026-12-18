# P05 - Context, sessions and memory

Use case: a claim conversation that runs over several days. The customer comes back tomorrow,
the claim moves on in between, the chat gets long, and next month the same customer opens a
new chat about something else.

Run it: `mvn test -Dtest=P05*` (one stage: `mvn test -Dtest=P05ContextTest#stage3*`)

## What you'll learn

- A **session** is the stored conversation of one claim, kept under an id (`claim-CLM-1001`).
  Resuming is just sending the same id again: Spring AI's **Session API** puts the stored history
  back into the prompt. With embedded **H2 in file mode** it survives a JVM restart.
- **Resume, fork or start fresh**: resume while the earlier context is still true; **fork** to
  explore two options (repair vs total loss) without mixing them; start a **fresh session with a
  summary** when old tool results are stale (the claim status changed).
- **Compaction** (trigger + strategy + summarizer) keeps a long session inside the window, but a
  summary loses **amounts, dates, ids and promises**. Keep those in a **case-facts block** that goes
  into every prompt and is never summarised.
- **Tool results grow the context fastest**: trim them at the source (40 fields to 5), put key
  facts **first** with clear headers (lost in the middle), and **check the token budget before
  every call**.
- **Long-term memory** (contact preferences, earlier claims) lives apart from sessions, per
  customer, and is **recalled only when relevant**.

## The concept in 2 minutes

The model API is stateless (P1): every call sends everything the model should know. So the
"conversation" is a list **you** keep and resend, and every message in it costs tokens on every
later call. The window is fixed (say 200k tokens, input + output). A claim chat over several days
fills it in a predictable order: tool results first (a claim record is far bigger than a
question), then chit-chat.

```
                       one model call (the context window)
  +-------------------------------------------------------------------------+
  | SYSTEM:  === CASE FACTS ===            <- exact amounts, dates, promises |  top: seen best
  |          === WHAT WE KNOW ABOUT ... === <- long-term memory, if relevant |
  |          instructions                                                    |
  | USER/ASSISTANT: "Summarize the conversation..." / summary   <- compaction|
  | USER / TOOL_CALL / TOOL_RESULT (trimmed to 5 fields) / ASSISTANT         |  middle: easy
  | USER / ASSISTANT                                (last N turns verbatim)   |  to overlook
  | USER: the new question                                                   |  end: seen best
  +-------------------------------------------------------------------------+
     ^ checked against the budget (window - room for the reply) before sending

  where each part lives:
     session log (append-only, per claim) --- active view --> history in the prompt
         |  COMPACTION event marks what the summary replaced; nothing is deleted
         +-- CLAIMDESK.CASE_FACT events ----------------------> CASE FACTS block
     long-term memory file (per customer) --- recall(question) --> WHAT WE KNOW block
```

Four decisions keep this working:

1. **Same claim, same facts -> resume.** Claim changed since the session's facts were recorded ->
   **fresh session** with a summary and "re-check with get_claim". A resumed session would hand
   the model an old `AWAITING_DOCUMENTS` result, and models trust what is in front of them.
2. **Too long -> compact.** Replace old turns with a summary, keep the last turns verbatim.
3. **Exact values never go through a summarizer.** They are stored as facts and rendered on top.
4. **Customer-level facts are not conversation.** They outlive the session, so they go in a
   separate store, and only the relevant ones come back.

## How it maps to Spring AI 2.1

| Idea | Spring AI 2.1 (artifact `spring-ai-session`, `-advisor`, `-jdbc`) | Here |
|---|---|---|
| Session store | `SessionService` (`DefaultSessionService`) over a `SessionRepository`: `InMemorySessionRepository`, or `JdbcSessionRepository` (schema `org/springframework/ai/session/jdbc/schema-h2.sql`) | `ClaimSessions.inMemory()`, `ClaimSessions.h2File(path)` |
| Session per claim | `CreateSessionRequest.builder().id(..).metadata(..)`, `findOrCreate`, `SessionAttributes.PRINCIPAL_NAME` | `ClaimSessions.open(claim)` |
| History in the prompt | `SessionAdvisors.builder(service).build()` -> `SessionTurnAdvisor` + `SessionMemoryAdvisor`; per call `.advisors(SessionAdvisors.session(id))` | `P05ContextTest.client(..)` / `ask(..)` |
| The log | `SessionEvent` (append-only), `EventType` (MESSAGE, COMPACTION, custom like `CLAIMDESK.CASE_FACT`), `EventFilter.active()` = active view, MESSAGE events only | `CaseFacts` stores facts as custom events |
| Compaction | `CompactionTrigger` (`TurnCountTrigger`, `TokenCountTrigger`), `CompactionStrategy` (`WindowCompactionStrategy`), `CompactionSummarizer` (`ChatModelSummarizer`) | stage 3, summarizer backed by its own `MockChatModel` |
| Token counting | `TokenCountEstimator` (default in compaction: JTokkit) | `TokenBudget.ESTIMATOR` = our chars/4, so all numbers agree |
| Session id for tools | `SessionAdvisors.builder(..).sessionIdInToolContext(true)` -> `ToolContext` key `SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY` | `CaseFacts.recordCaseFact` |
| Change the system prompt per call | `BaseAdvisor` + `Prompt.augmentSystemMessage(..)` | `CaseFactsAdvisor` |
| Fork | **not in the API**: plain Java from `findById`, `create`, `appendEvents(id, events, expectedVersion)` | `ClaimSessions.fork` |
| Stale check, trimming, budget, long-term memory | **not in the API**: plain Java | `ClaimSessions.resumeOrFresh`, `ResultTrimmer`, `TokenBudget`, `LongTermMemory` |

Advisor order matters. `SessionMemoryAdvisor` runs **inside** the tool loop (order +1000), so it
adds history and stores new messages on every model call of a turn. `CaseFactsAdvisor` (+1010)
comes after it and adds the facts block on top of the system message; `TokenBudget` is innermost
and measures the final prompt.

## Stage walkthrough

### Stage 1 - a named session per claim, resumed later

`mvn test -Dtest=P05ContextTest#stage1*`

Day 1: Priya asks about CLM-1001. Day 2: a **new** `ChatClient` (nothing shared but the session
store) gets "which day did you say?". It can only answer because the history is resent.

```
  [sessions] claim-CLM-1001: 5 events in the log, 4 messages in the active view, 1 case facts
CUSTOMER [claim-CLM-1001]: Sorry, which day did you say the assessor is coming?
ASSISTANT: 17 December 2026, as I mentioned earlier.
messages sent on day 2: 6 (system + stored history + question)
CUSTOMER [claim-CLM-1003]: Sorry, which day did you say the assessor is coming?
ASSISTANT: I'm sorry, I don't have our earlier conversation here. Which claim are you asking about?
```

5 events = 4 messages (user, tool call, tool result, answer) + 1 case fact (the claim status when
the session opened). Stage 1b does the same in H2 file mode, drops every object, builds a new
data source, repository and service on the same file (what a restarted JVM does), and resumes:

```
read back from ./target/p05-h2/sessions.mv.db: [USER, ASSISTANT, TOOL, ASSISTANT]
ASSISTANT: 17 December 2026, as I mentioned earlier.
```

- **Breakpoint:** `SessionMemoryAdvisor.before` (Spring AI, in `spring-ai-session-advisor`).
  Step over and look at the prompt it builds: stored messages first, then the new question.
- **Change and predict:** in stage 1b, build `after` with `ClaimSessions.inMemory()` instead of
  `h2File(file)`. (`fromDisk` is empty, `hasSize(4)` fails: in-memory sessions die with the objects
  that hold them.)

### Stage 2 - fork for options; start fresh when tool results are stale

`mvn test -Dtest=P05ContextTest#stage2*`

2a: Grace asks whether her hail-damaged car (CLM-1009) is worth repairing. We fork the session
twice and explore each option in its own copy:

```
  [sessions] forked claim-CLM-1009 -> claim-CLM-1009-repair (5 events copied)
ASSISTANT: For a repair we'd pay GBP 7,500.00: the GBP 7,750.00 estimate less your GBP 250.00 excess, ...
ASSISTANT: For a total loss we'd pay GBP 8,950.00: the GBP 9,200.00 valuation less your GBP 250.00 excess. ...
  [sessions] claim-CLM-1009: 5 events in the log, 4 messages in the active view, 1 case facts
  [sessions] claim-CLM-1009-repair: 7 events in the log, 6 messages in the active view, 1 case facts
```

The original is untouched; neither fork sees the other's figures. Without the fork, the second
option is answered with the first one still in the history, and a model can mix them up.

2b: Tom asked about his windscreen claim (CLM-1003, `AWAITING_DOCUMENTS`). Days later it is
`WITH_ASSESSOR`. Resuming naively:

```
CUSTOMER [claim-CLM-1003]: Any news on my windscreen claim?
| reply: stop_reason=end_turn (COMPLETED)  rule="SIMULATION: trusts the old tool result"
ASSISTANT: No news yet: we're still waiting for your windscreen repair quote.        <- wrong
decision: claim changed (AWAITING_DOCUMENTS since 2026-12-04 -> WITH_ASSESSOR since 2026-12-14): fresh session claim-CLM-1003-2026-12-14
ASSISTANT: Yes: we have your quote and the claim has been with the assessor since 14 December 2026. ...
```

`resumeOrFresh` compares the status stored as a case fact with the claim now. Different: new
session, seeded with the summarizer's summary plus a note **written by code** (code knows what
changed): "status changed ... re-check with get_claim". The model looks again and answers right.

- **Breakpoint:** `ClaimSessions.resumeOrFresh`, the `if (now.equals(recorded))` line.
- **Change and predict:** build `now` with status `"AWAITING_DOCUMENTS"` and
  `before.statusSince()`. (`decision.fresh()` is false, the same session is resumed and answers
  "No news yet"; the stage fails on `isTrue()`: correct behaviour, the claim did not change.)

### Stage 3 - compaction loses the numbers; the case-facts block keeps them

`mvn test -Dtest=P05ContextTest#stage3*`

Five turns about the burst pipe. Turn 2 gives the plumber's quote and gets a promise; the model
records both with `record_case_fact`. After turn 5 the `TurnCountTrigger(4)` fires and
`WindowCompactionStrategy.lastTurns(2)` hands turns 1-3 to `ChatModelSummarizer`. Its "model"
writes a summary without numbers (**SIMULATION**).

```
|   [SYSTEM] You are a conversation summarizer. Your task is to create a concise summary of ...
| reply: stop_reason=end_turn (COMPLETED)  rule="SIMULATION: summary without numbers (burst pipe)"
  [sessions] claim-CLM-1001: 20 events in the log, 6 messages in the active view, 3 case facts
CUSTOMER [claim-CLM-1001]: Remind me: what was the plumber's quote for the pipe, and by when will you call me back?
ASSISTANT: You shared the plumber's quote earlier and we'll call you back after the assessor's visit. I don't have the exact figures ...
```

6 messages in the view = the synthetic summary pair + the last 2 turns. The log still has all 20
events (the numbers are still searchable there), but the prompt does not. 3b repeats the run with
`CaseFactsAdvisor`:

```
ASSISTANT: The plumber quoted GBP 1,180.00 for the pipe (GBP 4,200.00 in total with the floor), and we promised to call you back by 19 December 2026.
=== CASE FACTS (exact values; trust these over the conversation) ===
- status: WITH_ASSESSOR since 2026-12-10
- plumber's quote: GBP 1,180.00 pipe + GBP 3,020.00 floor = GBP 4,200.00
- promise: a claims handler calls the customer back by 2026-12-19 with the assessor's decision
```

Facts are custom `CLAIMDESK.CASE_FACT` events. `EventFilter.active()` only takes MESSAGE events,
so the Session API never puts them in the history and never compacts them: the block is rebuilt
from them on every call.

- **Breakpoint:** `CaseFactsAdvisor.before`; and `WindowCompactionStrategy.compact` (Spring AI) to
  see which events are covered and which are preserved.
- **Change and predict:** in the test's `client(..)` helper, change `new TurnCountTrigger(4)` to
  `new TurnCountTrigger(10)`. (Five turns never exceed 10: no compaction, `hasSize(1)` on
  COMPACTION events fails. The window would keep growing until the budget stops it.)

### Stage 4 - trimmed results, key facts first, a token budget

`mvn test -Dtest=P05ContextTest#stage4*`

```
raw    : 40 fields, 269 tokens
trimmed: 6 fields, 43 tokens -> {"claimId":"CLM-1001","status":"WITH_ASSESSOR",...,"omittedFieldCount":35}
```

Then the same four lookups with a deliberately tiny model (window 1,600, 400 kept for the reply):

```
  [budget] 920 / 1200 input tokens (76%)
  [budget] 940 / 1200 input tokens (78%)
  [budget] 1223 / 1200 input tokens (101%)  <- OVER: not sent
NOT SENT: Prompt of 1223 tokens is over the input budget of 1200. Compact the session, ...
...
questions answered within budget: raw results 2/4, trimmed results 4/4
```

Every raw result adds ~280 tokens to **every** later call; trimmed, ~50. Note where the raw run
failed: on the second call of a turn, **after** the tool had run. Check (and compact) before a
turn, not only per call.

4c (**SIMULATION**, lost in the middle): the excess is in section 6 of the policy wording, in the
middle of a 5,000-character prompt. The mock "sees" only the first and last 1,500 characters:

```
middle (only inside section 6 of the wording) fact at char 3094 of 5231 -> Your excess is shown on your policy schedule; ...
first (facts block on top)                    fact at char 47 of 5313 -> Your excess for escape of water claims is GBP 250.00.
```

- **Breakpoint:** `TokenBudget.before`, and `ResultTrimmer.trim`.
- **Change and predict:** set `P05Script.EDGE_CHARS` to 3500. (Char 3094 is now inside the
  "seen" start, the middle layout answers exactly and the stage fails on `middle`. A real model's
  blind spot is not a fixed size either; that is why we don't rely on it.)

### Stage 5 - long-term memory, recalled in a new session

`mvn test -Dtest=P05ContextTest#stage5*`

In the CLM-1001 session Priya says "text me rather than ring; no visits or calls before 2pm".
The model saves two memories with `remember_about_customer` (the customer id comes from the tool
context, set by the application, never from the model):

```
  [long-term memory] PH-001: Prefers SMS to phone calls [always]
  [long-term memory] PH-001: Works nights: no visits or calls before 2pm [visit, assessor, call, appointment]
```

Then a restart (a new `LongTermMemory` on the same JSON file) and a **new** session with no
history. "When will the assessor come, and how will you let me know?":

```
recalled into the system prompt:
=== WHAT WE KNOW ABOUT THIS CUSTOMER (from earlier conversations) ===
- Prefers SMS to phone calls (learned 2026-12-16)
- Works nights: no visits or calls before 2pm (learned 2026-12-16)
ASSISTANT: We'll text you the assessor's time slot, and we'll book it for after 2pm.
```

The earlier motor claim (CLM-1002) is in memory too but was **not** recalled: nothing in the
question is about a car. Without memory the answer is "We'll give you a call...", exactly what
she asked us not to do. 5c: `forget("PH-001")` empties the file entry.

- **Breakpoint:** `LongTermMemory.recall`.
- **Change and predict:** in `P05Script`, change the "Works nights" tags to `["night"]`. (Not
  recalled for this question, the "notify, with memories" rule needs "before 2pm", the answer is
  the generic one and the stage fails.)

## Common mistakes and how the code avoids them

| Mistake | What goes wrong | Here |
|---|---|---|
| Treating the model as if it remembers | Day 2 has no idea what "that day" means | Session store + `SessionAdvisors.session(id)` on every call |
| Resuming a session whose tool results are stale | Confident, wrong answers from old data | `resumeOrFresh` compares stored status with the current one |
| Exploring options in one thread | Figures from option A leak into option B | `fork` |
| Trusting a summary for numbers | "You shared the quote" instead of GBP 1,180.00; broken promises | Case facts as non-message events, rendered every call |
| Putting facts in the system prompt once, at session start | They go stale, or get compacted with the history | Block rebuilt per call from the fact events |
| Storing whole tool results | Context fills with reserves, ledger codes, audit columns | `ResultTrimmer` (+ `omittedFieldCount` so the model knows more exists) |
| Key facts buried in a long document | Missed (lost in the middle) | Facts block first, with `===` headers |
| Finding out the prompt is too big from the API error | Failed turn, half-done tool work | `TokenBudget` before each call |
| Letting the model choose whose memory it writes | One customer's data in another's memory | Customer id from `ToolContext`, set by the app |
| Recalling all memories every time | Noise, cost, and privacy (irrelevant personal data in every prompt) | `recall` by tags, `always` only for contact preferences |
| Substring tags (`car` matches "card", "scarf") | Wrong memories recalled | Fine for a demo; production uses word matching or embeddings (P6) |

## Real model vs this mock (SIMULATION notes)

- **Summary drops numbers** (`summarizerRules`). A real summarizer keeps some numbers and drops
  others, unpredictably; asking it to "keep all figures" helps but is not a guarantee. The facts
  block is.
- **Trusts the old tool result** ("SIMULATION: trusts the old tool result"). A real model given a
  tool result in its history usually answers from it rather than calling the tool again,
  especially if nothing says the result is old.
- **Exact only if the figures are in the prompt** ("remind me" rule). True of real models too,
  except that a real one may also **invent** plausible figures. That is worse than the mock's
  honest "I don't have the exact figures".
- **Lost in the middle** (`nearEdges`, `EDGE_CHARS`). Real models recall facts at the start and
  end of a long context better than in the middle; the effect is gradual and model-dependent, not
  a hard 1,500-character edge.
- The mock always calls `record_case_fact` and `remember_about_customer` when its rule says so.
  A real model does it most of the time; production also extracts facts in code (amounts from a
  submitted quote, promises from a template) rather than depending on the model alone.

## What production would add

- **Real token counts**: the provider's tokenizer or token-count endpoint, the real window size
  per model, and `TokenCountTrigger` on the actual numbers (JTokkit for OpenAI-style tokenizers).
- **Compaction off the hot path**: `SessionAdvisors.builder(..).asyncCompaction(true)`, a cheaper
  model for summaries, a summary prompt that lists what must be kept, and a check that compaction
  did not drop any case fact.
- **Durable storage**: `JdbcSessionRepository` on Postgres, `deleteExpiredSessions` on a schedule,
  `timeToLive` matching data-retention rules, and the `conversation_search` tool
  (`SessionRecallTools`) to find things in compacted history.
- **Staleness from events, not polling**: claim-status change events invalidate sessions; facts
  carry a source and a timestamp.
- **Long-term memory with consent**: show customers what is remembered, let them correct or delete
  it (GDPR), encrypt it, never store sensitive categories, and expire old memories. Recall by
  embeddings (P6) plus filters.
- **Concurrency**: two channels writing one session; use `appendEvents` with `expectedVersion`
  (compare-and-set) and retry.
- **Metrics**: tokens per turn, compaction rate, budget rejections, recall hit rate (P11).

## Self-check questions

1. **Why does the day-2 `ChatClient` know what "which day" refers to, although it is a new object?**
   The history is not in the client; it is in the `SessionService` under `claim-CLM-1001`.
   `SessionMemoryAdvisor` loads the active view for that id and prepends it to the prompt.
2. **When do you resume a session and when do you start fresh?** Resume while what the
   conversation is based on is still true. Start fresh, with a summary and a note on what changed,
   when old tool results would mislead (here: the claim status changed).
3. **Why are case facts stored as custom session events, not as messages?** The Session API only
   puts MESSAGE events into prompts and compaction (`EventFilter.active()`). Custom events are kept
   in the log, never summarised, never dropped, and the advisor renders them fresh each call.
4. **Why trim tool results at the source instead of relying on compaction?** A result is resent
   with every later call until compaction runs, and compaction may summarise away the one field
   you need. Trimming keeps the useful fields exact and drops the rest at once.
5. **What is the difference between session memory and long-term memory?** Session memory is one
   conversation (per claim, compacted, can go stale). Long-term memory is per customer, outlives
   sessions, holds lasting facts, and is recalled selectively.

## Interview questions

1. **"Your agent's conversations get long. What do you do?"** Measure first (budget per call).
   Then: trim tool results, compact with a trigger and a window strategy, keep exact facts in a
   structured block that is never summarised, put key facts first, and start a fresh session with
   a summary when the conversation drifts or its data is stale.
2. **"What does compaction lose, and how do you protect against it?"** Specifics: amounts, dates,
   ids, commitments, and the reason behind decisions. Keep them as structured facts outside the
   conversation (recorded by tools or code), render them into every prompt, and test that a
   compacted session still answers "remind me" questions exactly.
3. **"How would you add memory across conversations, and what are the risks?"** A per-user store,
   written through a tool whose user id comes from the application, recalled by relevance. Risks:
   wrong or outdated memories, cross-user leakage, prompt bloat, and personal data. So: consent,
   view and delete, expiry, and no sensitive categories.
