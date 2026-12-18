# P11 - Multi-agent reliability and long runs

Use case: Kestrel Mutual's counter-fraud team scans an archive of 500 closed claims (CLM-5001..CLM-5500) for
suspicious repair-shop invoices: the same invoice number billed on two claims, and invoices dated before the loss.
Five scanner subagents each take a batch of 100 claims and read it in pages of 25. A shop-register subagent then
checks the shop behind most findings in two registers. One invoice-database shard goes down halfway, the registers
disagree, and the run crashes once. The report still has to be right about what it knows and what it doesn't.

The archive is generated in code (`InvoiceArchive`: 500 records would make an unreadable fixture), with 11 flags
planted on purpose, so the tests know the truth. Run files land in `target/p11/stageN/`.

```
mvn test -Dtest=P11*
mvn test -Dtest=P11ReliabilityTest#stage5*
```

## What you'll learn

- A subagent **retries transient failures itself** and passes up only what it can't fix, as a **structured error**: what failed, what it tried, its partial results, what is not covered, and the alternatives.
- The two classic mistakes: **hiding an error as an empty "success"**, and **stopping everything because one source failed**.
- **Coverage is part of the answer.** The report says which findings are solid and which areas have gaps, and it treats counts as lower bounds when part of the data was never read.
- **Provenance survives every step.** When two credible sources disagree, show both values with sources and dates. Dates tell a **change over time** apart from a real **contradiction**.
- **Long runs outlive one context and one process**: subagents do the verbose digging, a **scratchpad file** and **phase summaries** carry what matters forward, and a **manifest plus per-item state files** let a crashed run resume only the work that is left.

## The concept in 2 minutes

```
                          ArchiveScan (coordinator: a fixed plan, so code, P8)
                                         |
  phase 1    manifest: B1..B5 PENDING -> RUNNING -> DONE  (manifest.json + state/B1.json ...)
             +-----------+-----------+------+------+-----------+   5 virtual threads
             v           v           v             v           v
          scanner     scanner     scanner       scanner     scanner        ResilientSubagent:
            B1          B2          B3            B4          B5           ChatClient + ONLY scan_invoices,
             |           |           |        page 3: TIMEOUT x3   |       wrapped in RetryingTool
             |    timeout/429 on a page?      retries used up      |
             |    -> retried INSIDE the       -> ToolResult{isError, attempts, nextStep}
             |       subagent, invisible      -> model reports PARTIAL + SubagentError
             v                                                     v
   SubagentResult{scope, itemsChecked 50/100, findings[+source], error{failureType, attempted,
                  notCovered CLM-5351..CLM-5400, alternatives}}          never an exception, never a fake "empty"
             |
             +--> scratchpad.md   COVERED / FINDING [source] / GAP lines   (appended as results arrive)
             +--> state/B4.json, manifest B4 = DONE
                                         |
            PHASE 1 SUMMARY  <- re-read from scratchpad.md (not from memory; 341 tokens vs 50,511 read)
                                         |
  phase 2   shop-register subagent (task = goal + phase-1 summary) -> both registers, every value + date
                                         |
  report    ReportBuilder: prose | table of amounts | ESTABLISHED (incl. "changed over time") | CONTESTED | COVERAGE

  crash?    new ArchiveScan(same dir) -> manifest: B1,B2,B3,B5 DONE (read state files), B4 RUNNING -> run B4 only
```

## How it maps to Spring AI

| Idea | Here | Spring AI 2.1 |
|---|---|---|
| A subagent with only its tools | `ResilientSubagent.client` | `ChatClient.builder(model).defaultSystem(..).defaultToolCallbacks(wrapped)`, ToolCallingAdvisor runs the loop (P10) |
| Agent definitions | `SCANNER`, `SHOP_CHECKER` | P10's `AgentDefinition` record (plain Java: core Spring AI has no agent class) |
| Local retry around a tool | `ResilientSubagent.RetryingTool` | your own `ToolCallback` (two methods: `getToolDefinition`, `call(String)`) wrapping the one `ToolCallbacks.from(obj)` built. Spring AI has no retry for tool calls |
| What a tool's exception becomes | `RetryingTool`, `NaiveScans.FailFastTool` | `@Tool` methods wrap exceptions in `ToolExecutionException` (MethodToolCallback). `DefaultToolCallingManager` catches **only** `ToolExecutionException` and turns it into result text; any other exception escapes `ChatClient.call()` (checked in the 2.1 source) |
| Structured error for the model | `ToolResult` (P3) | your own record serialised as the tool result: Spring AI's `ToolResponse` has no isError flag |
| Fork for competing theories | stage 4c | Session API: `SessionService.create/appendMessage/getEvents`, `SessionAdvisors`; fork is P5's `ClaimSessions.fork` (the API has no fork) |
| Manifest, state files, scratchpad, report | `RunManifest`, `Scratchpad`, `ReportBuilder` | plain Java and files: Spring AI has no checkpointing or durable workflow state |
| Parallel subagents | `ArchiveScan.runPhase` | not Spring AI: `Executors.newVirtualThreadPerTaskExecutor()` |

## Stage walkthrough

### Stage 1 - local retry, structured errors, empty vs failed, the two anti-patterns
Expected: in 1a, B1's page 2 times out and then gets a 429. You see two `[retry]` lines (10 ms, 20 ms), then
`B1 ... 100/100 checked COMPLETE 2 finding(s)`. The tracer shows 5 model calls, and none of them contains an error:
the model never saw the blips. In 1b, B4's page 3 times out three times. The result is
`50/100 checked PARTIAL ... error: SOURCE_UNAVAILABLE at invoices-db/B4/page-3, not covered CLM-5351..CLM-5400`, with
`attempted [attempt 1: TIMEOUT, attempt 2: TIMEOUT, attempt 3: TIMEOUT]` and the alternatives. In 1c, the honest
`100/100 COMPLETE 0 finding(s)` sits next to `0/100 FAILED 0 finding(s)`: zero findings both times, and only the counts
tell them apart. In 1d, one timeout with no retry gives `100/100 COMPLETE 0 finding(s)`, the same shape as 1c's honest
result, although the truth is 2 findings. In 1e, all-or-nothing aborts after 24 model calls and keeps nothing.
Breakpoint: `ResilientSubagent.RetryingTool.call`, on `attempts.add(...)`. Look at `e.getCause()`: the
`FaultException` hidden inside Spring AI's `ToolExecutionException`.
Change and predict: in 1a, add a third fault, `failNext(..., TIMEOUT, RATE_LIMITED_429, OVERLOADED_529)`. (All three
attempts fail, so B1 comes back PARTIAL: 25/100 checked, the page-1 claims only, 0 findings, not covered
CLM-5026..CLM-5100. The test fails on `COMPLETE`. A retry budget is a decision too: how much waiting is a batch worth?)

### Stage 2 - coverage notes in the report
Expected: B1, B2, B3 and B5 are COMPLETE and B4 is PARTIAL, so 450/500 claims are checked and 7 findings found (the
truth is 11). The coverage list says `B5 ...: 100/100 checked, COMPLETE, nothing found` and
`Finding counts are LOWER BOUNDS`. It also says `CLM-5133 DUPLICATE_REF points to CLM-5388, which is in the unscanned
range`: a B2 finding names a partner claim that nobody has read.
Breakpoint: `ReportBuilder.coverage`, in the loop over `invoices`.
Change and predict: make the outage hit `invoices-db/B4/page-1` instead. (B4 is FAILED at 0/100, 400 claims are
checked and 5 findings found. Two findings now point into the gap, CLM-5042 -> CLM-5317 and CLM-5133 -> CLM-5388. The
test fails at the status check, which expects PARTIAL and gets FAILED.)

### Stage 3 - provenance, conflicts and dates, established vs contested, layout
Expected: the whole report. A one-paragraph summary (`500 of 500 ... 11 suspicious invoices, 10 of them from AquaDry
Restorations`) comes first, then a table of 11 invoices, each with `[invoice | invoices-db | date]`. Under ESTABLISHED,
the trading status `CHANGED OVER TIME (not a contradiction); current: DISSOLVED` (ACTIVE as of 2026-03-01, DISSOLVED
as of 2026-10-15). Under CONTESTED, two different registered addresses, both dated 2026-11-30, each with its record id.
Last comes the coverage list. 3c shows what "keep the latest value" would report: one address, no sign of a
disagreement, and SR-RS-01 gone.
Breakpoint: `ReportBuilder.build`, on `boolean sameDate = ...`.
Change and predict: in `InvoiceArchive.SHOP_RECORDS`, date the companies-registry address `2026-12-05`. (The address
becomes CHANGE_OVER_TIME with current value "14 Mill Lane", CONTESTED is empty, and the prose drops "the registers
disagree". The values are the same, only a date changed. Dates decide how a disagreement is read, so wrong dates in
the sources mislead the report.)

### Stage 4 - scratchpad, delegation, phase summaries, forked theories
Expected: `scratchpad.md` has 18 lines (COVERED, FINDING with its source, GAP) in the order results arrived. Next comes
the PHASE 1 SUMMARY, sorted, with coverage, 7 key findings that each end in `[... | invoices-db | ...]`, the open
questions (the B4 gap, and `FlowFix Plumbing: 1 finding, no pattern yet`), and `Next: check the standing of AquaDry
Restorations`. Then the token numbers:
```
  tokens read by subagents (all their calls)  50511
  5 results handed to the coordinator           643
  phase-1 summary seeding phase 2               341
```
In 4c, two forks of one session test theory A ("on purpose", SUPPORTED) and theory B ("billing glitch", NOT
SUPPORTED). Each fork's history holds only its own theory, and the original session holds neither.
Breakpoint: `ArchiveScan.summarisePhase1`. It reads the file, not the results in memory. Also look at
`model.lastPrompt()` after the run: the shop agent's task is the goal plus the summary. No raw invoice is in it.
Change and predict: in `ArchiveScan.runItem`, comment out `scratchpad.record(result)`. (The phase-1 summary is empty,
phase 2 checks no shop, and the report still lists the invoices, because those come from the state files, but it has
no register facts. A summary is only as good as the notes it is built from. The test fails at the first scratchpad check.)

### Stage 5 - a simulated crash, then resume from the manifest
Expected: the first run "dies" right after B4 starts. The manifest on disk says `B1, B2, B3, B5 DONE` and
`B4 RUNNING, starts=1`. A brand-new `ArchiveScan` on the same directory prints `4 item(s) already done, running [B4]`.
It makes 7 model calls (B4's 5 and the shop agent's 2) where an uninterrupted run makes 27. B4 ends with `starts=2`,
and the report text is identical to a clean run's.
Breakpoint: `RunManifest.done`. The result file is written before the item is marked DONE. Stop in between, and
think about what a crash there would cause.
Change and predict: use `crashAt("SHOP:AquaDry Restorations")`. (Phase 1 finishes, so all five batches are DONE and
the 5a assertion fails because B4 is no longer RUNNING. A resume would skip phase 1 entirely, rebuild the summary from
the scratchpad and make just 2 model calls.)

## Common mistakes and how the code avoids them

| Mistake | How the code avoids it |
|---|---|
| Every blip goes up to the coordinator | `RetryingTool` retries timeouts, 429 and 529 inside the subagent with exponential backoff (stage 1a) |
| "Operation failed" | `SubagentError`: failureType, source, attempted, notCovered, alternatives (1b) |
| Catch everything and return an empty list | Results carry `itemsChecked`/`itemsInScope`, and `status()` is derived: a result with an error can't claim COMPLETE (1c, 1d) |
| One failed source aborts the run | `ArchiveScan.runPhase` treats every result as data; only a real crash stops it (1e vs stage 2) |
| A report that hides its gaps | ReportBuilder's COVERAGE: per-batch counts, lower bounds, findings that point into gaps (stage 2) |
| Picking one value when sources disagree | Same subject + attribute: dates decide between change and contradiction; contested values all shown (stage 3) |
| Provenance lost in summaries | Source travels as data in every Finding, scratchpad line, phase summary and report row (stages 3, 4) |
| Raw data piling up in the coordinator | Subagents read 50k tokens; the coordinator holds 643; the next phase gets 341 (stage 4) |
| Notes kept only in memory | `scratchpad.md` is appended to and re-read; the phase summary is a file too (stage 4) |
| A crash means starting over | `manifest.json` + `state/*.json`, atomic writes, result before DONE, idempotent items (stage 5) |
| Mixing competing theories in one context | Forked sessions, one theory each (stage 4c) |

## Real model vs this mock (SIMULATION notes)

- **Paging and counting.** The mock scanner follows `nextPage` and counts what it read, without mistakes. A real model
  can stop early, skip a page or miscount. That is why `itemsChecked` matters, and why production would compute
  coverage from the tool-call log in code rather than trust the agent's own number.
- **Reporting a failure honestly.** The prompt asks for partial results plus an error, and the mock always complies
  (`P11Script.partialReport`). Real models usually do, but not always, so the structured `ToolResult` and the
  code-derived `status()` must not depend on the model's honesty.
- **Not resolving disagreements.** The shop agent's prompt says "report both, don't pick", and the mock obeys. Real
  models tend to reconcile quietly ("the address is 14 Mill Lane"). Here the coordinator's code makes that decision,
  in `ReportBuilder`, where it can be tested.
- **Theory testing.** The forked theory testers return fixed verdicts, and only if the forked history contains the
  phase-1 evidence. A real model would reason over it. The mock can show that the contexts stay separate, not how good
  the reasoning is.
- **Detection rules.** Not a simulation: the duplicate and date checks are plain Java inside `scan_invoices`. Rules
  that can be code should be code. The agent's job is the paging, the error handling and the report.

## What production would add

- Retry with jitter, a total time budget per item, and a circuit breaker per source (P13 does this for model calls).
- Re-running items that ended PARTIAL or FAILED once the outage is over, taken from the manifest (a "retry failures
  only" command, like P13's batch resubmit).
- Checkpoints inside an item (page-level progress), so a resumed B4 doesn't re-read pages 1-2.
- A real durable store for the manifest and state (a database row per item, with leases) instead of files, so two
  workers can't run the same item.
- Coverage computed from the tool-call log, not from what the agent says it covered.
- Source credibility rules (which register wins for which field), with a person deciding contested facts in a review queue.
- Tracing across coordinator and subagents, plus cost per item (P13). Access control for archive reads (P12).

## Self-check questions

1. **Why does the retry live inside the subagent and not in the coordinator?** The subagent knows the call, its
   input and whether the fault is transient. A blip a retry fixes is noise, and passing it up would only fill the
   coordinator's context and invite it to over-react.
2. **Two batches both report zero findings. How do you know whether both were really scanned?** Compare
   `itemsChecked` with `itemsInScope`, and check for an error. "100/100, nothing found" is an answer; "0/100, FAILED"
   is not.
3. **Why can't the hiding anti-pattern be detected downstream?** It returns exactly the shape of an honest clean
   result: full count, no findings, no error. The lie has to be prevented where it is told.
4. **The registers give different values with different dates. Contradiction?** Not necessarily. Ordered dates
   suggest a change over time, where both values were true and the latest is current. The same date with different
   values is a contradiction to show, not resolve.
5. **Why is the result file written before the manifest says DONE?** A crash between the two leaves the item
   RUNNING, so it is re-run. The other order could leave a DONE item with no result. Re-running is safe only because
   the work is idempotent.

## Interview questions

1. **"One of your five subagents fails halfway. What does the system do?"** The subagent retries transient errors
   locally with backoff. If it still can't finish, it returns its partial results with a structured error: what
   failed, what was tried, the uncovered range and the alternatives. The coordinator keeps going with the others and
   puts the gap in the report as coverage, with counts as lower bounds. It never returns an empty success and never
   aborts the whole run.
2. **"How do you keep a multi-hour agent job from losing work or context?"** Keep the digging in subagents and pass
   back compact, cited results. Append key findings to a scratchpad file and summarise each phase from it, so the
   summary seeds the next phase. Keep a manifest of work items with per-item state files, written atomically, result
   before DONE, so a restart resumes only the unfinished, idempotent items.
3. **"Two trustworthy sources disagree in your agent's research. What should the output look like?"** Both values,
   each with its source and date. If the dates are ordered, it is likely a change over time: say so and give the
   current value. If they share a date, mark it contested and route it to a person. Keep established and contested
   findings in separate sections so readers know what they can rely on.
