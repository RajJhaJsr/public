# P10 - Multi-agent orchestration

Use case: investigating a suspicious large claim at Kestrel Mutual. CLM-1010 (Owen Price, PH-008) claims 18,400
for a frozen pipe that burst in the loft on 27 Nov 2026. A coordinator and five specialist subagents (policy history,
payments, repair shop, weather, prior claims) dig through the records, and a synthesis agent turns their
findings into one cited report. The new fixtures are `policy-changes.json`, `payouts.json`, `repair-shops.json`,
`shop-invoices.json` and `prior-claims.json`, plus CLM-1010, PH-008 and POL-H-2006 added to the existing files.

```
mvn test -Dtest=P10*
mvn test -Dtest=P10MultiAgentTest#stage4*
```

## What you'll learn

- When one agent's tools and context get too big, split the work: a **coordinator** plus **specialised subagents**, hub-and-spoke, so every message passes through one place.
- A subagent starts with an **empty context**. The task text is all it knows, so the coordinator must put every fact and every earlier finding into it.
- An agent is **data**: a name, a description (the coordinator chooses by it), a system prompt and its own tools. Spawning is just another tool, and only the coordinator has it.
- **Structured handoffs** keep findings and their sources apart, so attribution survives synthesis. A **gap check** plus targeted re-delegation closes what the first round missed.
- Multi-agent **multiplies tokens** (4.5x here). For a simple question, a single agent is the better choice.

## The concept in 2 minutes

```
                       user: "Investigate CLM-1010: is this large claim suspicious?"
                                              |
                                   +----------v-----------+   tools: get_claim, spawn_subagent
                                   |     COORDINATOR      |   prompt: goal + quality bar + agent catalogue
                                   |  (hand-written loop) |   history: every task out, every handoff back
                                   +----------+-----------+
       round 1: ONE reply with 5 spawn_subagent calls -> 5 virtual threads, at the same time
      +-------------+------------+------+-------+-------------+
      v             v            v              v             v
 policy-history  payments   repair-shop      weather     prior-claims     each: [system prompt, task]
 get_policy_     list_      get_repair_shop  get_weather  list_prior_    and ONLY its own tools
 history         payouts    list_shop_inv.   _events      claims
      |             |            |              |             |
      +-------------+---- Handoff{findings[statement + source{id, system, date}], gaps[]} ----+
                                              |
       round 2: spawn synthesis with ALL handoffs as JSON     (tool: verify_fact only)
                                              |
                                gaps? "nobody checked who repaired CLM-0788 / CLM-0912"
                                              |
       round 3: targeted follow-up -> repair-shop, task = gap + facts + the prior-claims findings WITH sources
       round 4: synthesise again -> no gaps -> coordinator writes the final report (end_turn)
```

The coordinator is P2's agentic loop with one change: the tool calls in one reply run in parallel. Each subagent is
also P2's loop, run by ChatClient's ToolCallingAdvisor, inside its own small conversation.

## How it maps to Spring AI

| Idea | Here | Spring AI 2.1 |
|---|---|---|
| Agent definition | `AgentDefinition` record, `Agents` | plain Java: core Spring AI has no agent or subagent class (Spring AI Agents is a separate project, excluded by the rules) |
| One client per agent | `SubagentRunner` constructor | `ChatClient.builder(model).defaultSystem(prompt).defaultToolCallbacks(ownTools).build()` |
| Subagent tool loop | `SubagentRunner.run` | `ToolCallingAdvisor`, auto-added by ChatClient |
| Only its own tools | `allowedTools` filter | the model is only told about the request's tools; if a model asks for any other tool, `DefaultToolCallingManager` throws `IllegalStateException: No ToolCallback found for tool name` |
| spawn_subagent | `Coordinator` constructor | `FunctionToolCallback.builder(name, Function<SpawnRequest, Handoff>).inputType(SpawnRequest.class)`: the schema comes from the record and `@ToolParam`, and the Handoff result is returned as JSON |
| Parallel spawns | `Coordinator.runAllAtOnce` | NOT built in: `DefaultToolCallingManager` runs a reply's tool calls one by one (a for-loop, checked in the 2.1 source). So the coordinator uses `ChatModel` + `ToolCallingChatOptions` in a hand-written loop and runs the calls with P8's `ParallelRunner` |
| Tool results back | `Coordinator.investigate` | `ToolResponseMessage.builder().responses(List<ToolResponse>)` |
| Investigation tools | `InvestigationTools` | `@Tool` / `@ToolParam`, `ToolCallbacks.from(obj)` |
| Coordinator prompt | `prompts/v1/coordinator-system.st` | `PromptTemplate` with `{insurer}` and `{agents}` (the catalogue built from the definitions) |

## Stage walkthrough

### Stage 1 - definitions, spawn_subagent, isolated context
Expected: seven definitions, and only `coordinator` has `spawn_subagent`. Giving a subagent that tool makes
`SubagentRunner` throw `only the coordinator may spawn`. Next comes the spawn tool as the model sees it: name,
description and a JSON schema with `agent` and `task`, both required. Then the weather agent gets
`"Check the weather for this claim."`. It received 2 messages (its system prompt + that task), calls no tool and
reports `gaps=[The task gives no loss date and no location, and I cannot see the claim. Send both.]`. With the full
task it cites `[WX-2611-B | met-office-feed | 2026-11-25]`.
Breakpoint: `SubagentRunner.run` on `client.prompt().user(request.task())`. `request.task()` is the agent's whole
knowledge of the case.
Change and predict: remove `loss date 2026-11-27` from `P10Data.FACTS`. Does the full weather task still work?
(Yes: `reported 2026-12-01` is still an ISO date, so the mock's "has a date" check passes. A real model would look
up the wrong week. The fix is the same either way: the coordinator must send the facts that matter.)

### Stage 2 - one agent for a simple question, parallel spawns for a complex one
Expected: for "earlier claims" there is one round that spawns only `prior-claims`, and the reply lists CLM-0788 and
CLM-0912 with sources. For "investigate", five runs on virtual threads all start at about 8 ms and end at about 322 ms:
`wall-clock ~318 ms, one after another would be ~1577 ms`. Every source id is cited by exactly one agent (2c). A
synthesis over only repair-shop + payments reports three `not covered` gaps (2d).
Breakpoint: `Coordinator.runAllAtOnce`. Five ToolCalls in one AssistantMessage.
Change and predict: in `Coordinator.runAllAtOnce`, replace `ParallelRunner.sections(tasks)` with a plain loop. (The
test fails on `wall < oneByOne / 2`: about 1.5 s instead of 0.3 s. That is what ToolCallingAdvisor would do.)

### Stage 3 - structured handoffs and scoped tools
Expected: eight findings, each with `[id | system | date]`, in the same order as the sources the specialists found.
The same findings sent as prose come back `[no source]`, with the gap `none of them can be cited or verified`.
Then a cost table: the synthesis agent with only `verify_fact` makes 2 calls and uses 1,720 input tokens. With all 7
tools it uses 3,118 input tokens (seven tool definitions sent on every call, plus raw records) and calls
`list_payouts, get_repair_shop, list_prior_claims`, redoing the specialists' work instead of checking it.
Breakpoint: `P10Replies.synthesise` on `task.contains(Handoffs.PROSE_MARKER)`.
Change and predict: in `Agents.subagents()`, give the synthesis agent `get_repair_shop` as well as `verify_fact`.
(Every synthesis run breaks, so stages 2 and 4 fail too. Stage 3c's scoped run shows it most plainly: `IllegalStateException: No ToolCallback found for tool name: list_payouts`.
With a data tool in its prompt, the mock re-investigates and also asks for `list_payouts`, which the agent does not
have, and Spring AI refuses to run a tool that is not in the request. One extra tool changes behaviour.)

### Stage 4 - goal-based prompts, gap check, re-delegation
Expected: with the numbered-steps task the repair-shop agent reports only `not on the approved repair network`. With
the goal task it also finds `INV-AD-5521 ... billed on two different claims` (SIMULATION). Then the full run in the
trace: ROUND 1 spawns five agents, ROUND 2 the synthesis with one gap (`nobody checked who repaired them`), ROUND 3
spawns `repair-shop` with a follow-up task that carries `[CLM-0788 | claims-archive | 2023-12-11]`, and ROUND 4 a
synthesis with `gaps []`. The final report has ten cited findings and the recommendation to refer the claim and hold
PAY-7310. That is 8 subagent runs in all.
Breakpoint: `Coordinator.investigate` on `history.add(reply)` in round 3. Read the follow-up task in the tool call.
Change and predict: set `Coordinator.MAX_MODEL_CALLS` to 5. (Calls 1-5 are get_claim, the fan-out, synthesis, the
follow-up and the second synthesis. The loop ends before call 6 could write the report, so the run throws
`did not finish within 5 model calls`. The cap is a safety net set well above the normal path; it must never be
the way a run normally stops.)

### Stage 5 - tokens and cost: single agent vs multi-agent
Expected:
```
  run                             calls tokens in       out     cost $    biggest prompt
  single agent, simple question       3      4329        33   0.008988              1534
  multi-agent,  simple question       5      3576       295   0.010102              1145
  single agent, investigation         5      8840       176   0.019440              2184
  multi-agent,  investigation        22     23729      4029   0.087748              4472
  multi-agent investigation costs 4.5x the single agent
```
Look at `out`: the coordinator writes every task and copies every handoff into the synthesis task, and output tokens
cost 5x input. Look at `biggest prompt` too: the subagents' contexts stay small, but the **hub** collects every
handoff, so the coordinator ends up with the largest prompt.
Change and predict: change `SIMPLE` to "Investigate CLM-1010's prior claims". (Without the words "earlier claims",
the keyword rule fans out to all five agents and runs the whole investigation, so the multi-agent "simple" row costs
about $0.088 instead of $0.010: the price of choosing agents badly. A real coordinator reads the question, not
keywords, but it can make the same mistake.)

## Common mistakes and how the code avoids them

| Mistake | How the code avoids it |
|---|---|
| Assuming a subagent "knows the case" | Every task carries the facts (`P10Data.FACTS`). The follow-up carries earlier findings with sources (stage 1c, 4b) |
| Every agent gets every tool | `SubagentRunner` gives each ChatClient only `allowedTools`. Synthesis gets just `verify_fact` (stage 3c) |
| Subagents that spawn subagents | Only the coordinator has `spawn_subagent`; the runner refuses any definition that lists it |
| Spawns run one after another | All tool calls in one coordinator reply run on virtual threads (stage 2b) |
| Prose handoffs ("summarise in a few lines") | `Handoff` = findings + `Source{id, system, date}` as JSON; prose is shown failing (stage 3b) |
| Step-by-step task prompts | Tasks state goal, facts, scope and quality bar (stage 4a) |
| Overlapping or missing scope | Each task names its scope and what others cover. The synthesis lists uncovered areas (stage 2c, 2d) |
| Stopping after one round | The gap check and a targeted follow-up, then synthesise again. `MAX_MODEL_CALLS` is only a safety net |
| A failed subagent kills the run | Unknown agent, bad JSON or a tool error come back as a handoff with a gap, as P2 taught |
| Multi-agent for everything | Stage 5: a simple question goes to one agent, or a single agent outright |

## Real model vs this mock (SIMULATION notes)

- **Choosing agents.** The mock picks by keywords ("earlier claims" = one agent, "investigate" = five). A real
  coordinator reads the agent descriptions and the question. Descriptions matter for the same reason tool
  descriptions do in P3, but the mock can't show a model weighing them.
- **Numbered steps vs goals.** The mock follows numbered steps literally and only does more with a goal. Real
  models also tend to stop once the listed steps are done. The mock just makes that tendency certain and visible.
- **A synthesis agent with data tools re-investigates.** Real models often use tools that are available, even
  outside their role. The mock always does, so stage 3c shows the cost every time.
- **The cross-agent gap.** The mock's synthesis flags one specific pattern (prior claims found, repairer not
  checked). A real model might notice it, notice others, or miss it. That is why the coordinator's quality bar
  asks for gaps explicitly, and why P9-style evals should measure it.
- **Findings.** Each subagent's handoff is scripted (`P10Data`). Its tools really run over the fixtures, and every
  cited id exists, so `verify_fact` checks real records. A real agent would write the findings from the tool results.
- **Latency.** `simulatedLatency` sleeps 300 ms per subagent so parallelism shows in wall-clock time. The mock
  itself answers in microseconds.

## What production would add

- A budget per investigation (tokens, cost, wall-clock) and per subagent, with a cut-off. P13 builds the budget guard.
- Retries and structured errors inside subagents, a coverage note in the report when a source failed, and crash
  recovery from a manifest (P11).
- One trace across coordinator and subagents (a parent span per spawn) so you can see who spent what (P13).
- Subagent outputs validated against the Handoff schema (P7 tool-schema extraction instead of free JSON), with a
  retry on invalid output.
- Limits on fan-out (max parallel spawns), rate-limit-aware scheduling, and cheaper model tiers for simple agents.
- Evals for the orchestration itself: right agents chosen, no duplicated sources, gaps found, final report grounded (P9).
- Access control: subagents act with the signed-in investigator's permissions (P12).

## Self-check questions

1. **Why did the weather agent fail in stage 1c even though it has the right tool?** It only saw its system prompt
   and the thin task. Without a date or place it had nothing to look up, and it can't see the coordinator's history.
2. **Why is spawning a tool instead of a method the coordinator code just calls?** Then the model decides when and
   whom to spawn, through the same mechanism as any tool. Giving or withholding the tool decides who can spawn.
3. **Why does the coordinator use a hand-written loop instead of ChatClient?** ChatClient's ToolCallingAdvisor
   runs a reply's tool calls one by one, but parallel spawns are a main reason to have subagents.
4. **What does keeping `Source` apart from `statement` buy you?** The synthesis and the final report can cite and
   verify every line, and nothing has to parse ids back out of prose. Prose handoffs lose all of that (stage 3b).
5. **When is a single agent the better choice?** When the task is simple or its context fits comfortably in one
   conversation. Multi-agent pays for focus and parallelism with more calls and tokens: 4.5x here.

## Interview questions

1. **"How would you design a multi-agent system for investigating fraud?"** Hub-and-spoke: a coordinator with a
   goal-based prompt and a spawn tool, and specialists defined as data (description, prompt, minimal tools).
   Independent spawns run in parallel. Handoffs are structured, with findings separate from sources, and a
   synthesis agent with only a verify tool combines them. Then a gap check with targeted follow-ups. Add budgets,
   tracing and evals on top.
2. **"Your subagents keep missing things the coordinator already knew. Why?"** Subagents start with an empty
   context. Everything they need, including earlier findings with their sources, must be in the task. Write tasks
   as goal, facts, scope and quality bar, and check the coordinator's tasks in traces and evals.
3. **"When would you NOT use multiple agents?"** For simple or sequential tasks, or tasks whose context fits in one
   window. Here multi-agent cost 4.5x for the same answer. Use it when the work splits into parts that are
   independent and big enough that separate, focused contexts and parallel runs are worth the extra tokens.
