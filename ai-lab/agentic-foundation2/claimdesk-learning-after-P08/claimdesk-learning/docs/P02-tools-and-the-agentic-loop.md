# P02 - Tools and the agentic loop

Use case: a policyholder of **Kestrel Mutual** asks "What's happening with my claim?". The
answer is not in the model; it is in our claim system. So we give the model three read-only
tools and let it decide which to call.

Run it: `mvn test -Dtest=P02*` (one stage: `mvn test -Dtest=P02LoopTest#stage2*`)

## What you'll learn

- A **tool** is a Java method the model may *ask* your application to run. The model sees only
  the tool's name, description and JSON input schema. Your code runs the method and sends the
  result back.
- The model picks tools **from their descriptions**, so a description says what the tool does,
  gives the input format with an example, and says when *not* to use it.
- The **agentic loop**: call the model; while the stop reason is `tool_use`, run every requested
  tool, append the tool-call message and the results to the history, and call again. Stop on
  `end_turn`.
- Several tool calls can come in **one reply**, and a failing tool returns its error **as a tool
  result**, so the model can react and the loop does not crash.
- Why "the reply has text", "the model said done" and "N iterations" are wrong stop rules, when a
  hard-coded sequence beats a model-driven loop, and how ChatClient's `ToolCallingAdvisor` runs
  the same loop for you.

## The concept in 2 minutes

The model cannot run code, open a database or call an API. What it *can* do is reply "please run
`get_claim` with `{"claimId":"CLM-1001"}`" and stop with `stop_reason = tool_use`. Your
application runs the method, puts the result in the conversation and calls the model again. That
repeat-until-done is the **agentic loop**: the model decides the steps, your code executes them.

```
 YOUR APP                                                       MODEL API
 --------                                                       ---------
 history = [system, user]
 tools   = [get_policyholder, get_claim, list_claim_documents]
           (sent as name + description + JSON schema; never the Java code)

 loop:
   Prompt(history, tools) -------------------------------------->  reads everything,
                                                                   writes ONE reply
   <------------------------------------------------------------  stop_reason, text?, tool calls?
   switch stop_reason:
     end_turn -> history += reply; return reply.text                         FINISHED
     tool_use -> for each tool call (id, name, JSON args):
                    result = run the Java method   (an exception becomes result text)
                 history += the assistant message with the tool calls
                 history += ONE tool-result message with all results, matched by id
                 call again
     other    -> max_tokens / refusal mid-task: handle it (P1) or fail loudly
   safety net: more than N model calls -> THROW (never "return what we have")
```

What the model saw on each call of stage 2:

```
call 1  [system, user]                                    -> tool_use  get_policyholder
call 2  + [assistant: get_policyholder] + [tool result]   -> tool_use  get_claim
call 3  + [assistant: get_claim]        + [tool result]   -> tool_use  list_claim_documents
call 4  + [assistant: list_docs]        + [tool result]   -> end_turn  "Your burst pipe claim ..."
```

**Model-driven vs hard-coded.** In a *workflow* your code fixes the steps ("email -> first claim
-> documents -> template"). It is cheap, fast, predictable and easy to test, and it fits
high-volume tasks whose shape never changes. In an *agent* the model picks the next step from
what it has learned so far. It costs more calls and needs guard rails, but it copes when the
question changes ("my *car* claim", "*all* my claims", a claim id instead of an email). Use the
simplest one that works (P8 goes deeper).

## How it maps to Spring AI 2.1

Every class below was checked against the Spring AI **2.1.0** source jars.

| Concept | Spring AI 2.1 | In this project |
|---|---|---|
| A tool | `@Tool(name, description)` on a method, `@ToolParam(description, required)` on parameters | `core/tools/ClaimTools` |
| Tool object -> callbacks | `ToolCallbacks.from(obj)` (package `org.springframework.ai.support`) -> `MethodToolCallback[]` | `ClaimStatusAgent` constructor |
| What the model sees | `ToolCallback.getToolDefinition()` -> `ToolDefinition.name()`, `description()`, `inputSchema()` (JSON Schema generated from the parameters) | stage 1a |
| Sending tools | Low level: `ToolCallingChatOptions.builder().toolCallbacks(...)` in the `Prompt`. High level: `chatClient.prompt()...tools(obj)` | `AgentLoop`, `ClaimStatusAgent.askWithChatClient` |
| The model's request | `AssistantMessage.getToolCalls()` -> `ToolCall(id, type, name, arguments)`; finish reason `tool_use` -> `FinishReasonCategory.TOOL_CALL` | `AgentLoop.run` |
| Tool results | `ToolResponseMessage` holding `ToolResponse(id, name, responseData)`, one message for all results of a reply | `AgentLoop.oneRoundTripByHand` |
| Running tools | `ToolCallingManager.executeToolCalls(prompt, response)` -> `ToolExecutionResult.conversationHistory()` (= history + tool-call message + results) | `AgentLoop.run` |
| Tool exceptions | `MethodToolCallback` wraps them in `ToolExecutionException`; `DefaultToolExecutionExceptionProcessor` returns the message as the result (unless `alwaysThrow(true)` or `rethrowExceptions(...)`) | stage 3b |
| Loop inside ChatClient | `ToolCallingAdvisor`, auto-registered at order `HIGHEST_PRECEDENCE + 300`; loops while `chatResponse.hasToolCalls()` | stage 5 |
| Built-in limits (new in 2.1) | `ToolCallingManager.builder().maxCallsPerTool(n)` / `.maxTotalToolCalls(n)`, per turn, defaults **40** and **150**; `ToolCallLimitExceededException` | stage 5c |
| Human confirmation (P4) | `@Tool(requiresConfirmation = true)`, `ToolCallConfirmationRequiredException`, `ToolCallDecisions` | later |

Things that changed in 2.x and matter here:
- **Models no longer run tools themselves.** 1.x models looped internally unless you set
  `internalToolExecutionEnabled(false)`; that option is gone. The loop lives in
  `ToolCallingAdvisor` or in your own code (this project's `AgentLoop`).
- `ChatClient...tools(Object...)` replaces the deprecated `toolCallbacks(...)`. It takes `@Tool`
  objects, `ToolCallback`s and `ToolCallbackProvider`s.
- `ToolCallAdvisor` is deprecated in favour of `ToolCallingAdvisor`. Registering your own (as
  `ClaimStatusAgent` does) stops ChatClient adding a second one; only one is allowed.
- `DefaultToolCallingManager` only runs tools attached to the request (resolution fallback is
  off by default since 2.0.1). A model cannot call a tool you did not offer.
- The `ToolCallingAdvisor` sums token usage over all rounds into the final `ChatResponse`.

Files for P2:
- `core/Domain` - Policyholder, Claim, ClaimDocument records
- `core/Fixtures` - JSON loader (Jackson 3, `tools.jackson`), `fixtures/*.json`
- `core/tools/ClaimTools` - `get_policyholder`, `get_claim`, `list_claim_documents`
- `core/MockRule` - two new conditions: `andUserAsked`, `andToolResultMentions`
- `core/AgentTracer` - the newest message (the fresh tool result) is now printed at full length
- `core/MockChatModel` - the "No rule matched" error now shows a tool result's name and data
  (tool-result messages have no text of their own)
- `p02_loop/AgentLoop` - one round trip by hand, then the loop
- `p02_loop/NaiveLoops` - the three wrong stop rules (don't copy)
- `p02_loop/ClaimStatusAgent` - prompt + tools, answered four ways
- `p02_loop/P02Script` - the mock's rules
- `prompts/v1/claim-status-system.st`

## Stage walkthrough

Every model call prints a block (from `AgentTracer`). `[app runs tool]` lines come from
`ClaimTools`: they show your application running the method *between* model calls. `[loop]`
lines come from `AgentLoop`.

### Stage 1 - one tool round trip, by hand

**1a** prints all the model ever learns about each tool:

```
get_claim
  description : Get one claim by its claim id: status and the date it entered that status, ...
                Input example: {"claimId": "CLM-1001"}. Claim ids are CLM- followed by four digits.
                Use it whenever the question is where a claim stands.
                It does not list documents: use list_claim_documents for that.
  input schema: { "type" : "object",
                  "properties" : { "claimId" : { "type" : "string", "description" : "Claim id, e.g. CLM-1001" } },
                  "required" : [ "claimId" ], "additionalProperties" : false }
```

**1b** `AgentLoop.oneRoundTripByHand` does five visible steps: call with tool definitions; see
`tool_use`; find the `ToolCallback` by name and call it with the JSON arguments; append the
assistant message and a `ToolResponseMessage` carrying the same call id; call again.

```
+-- model call #1 ---------------------------------------- mock-sonnet
| messages sent: 2
|   [USER] What is the status of claim CLM-1001?
| reply: stop_reason=tool_use (TOOL_CALL)  rule="by id: ask for get_claim"
|   [TOOL_CALL] get_claim {"claimId":"CLM-1001"}  id=toolu_mock_0001
| tokens: in=691 out=8  cost=$0.001462
+----------------------------------------------------------------------
  [app runs tool] get_claim(CLM-1001)
+-- model call #2 ---------------------------------------- mock-sonnet
| messages sent: 4
|   [TOOL_CALL] get_claim {"claimId":"CLM-1001"}  id=toolu_mock_0001
|   [TOOL_RESULT] get_claim -> {"claimId":"CLM-1001",...,"status":"WITH_ASSESSOR","statusSince":"2026-12-10",...}
| reply: stop_reason=end_turn (COMPLETED)  rule="by id: answer from the result"
|   [ASSISTANT] Claim CLM-1001 (the burst pipe in your kitchen) has been with the assessor since 10 December 2026...
```

Note `in=691` for a one-line question: about 500 of those tokens are the three tool definitions,
which are sent (and billed) on **every** call.

- **Breakpoint:** `AgentLoop.oneRoundTripByHand`, on `tool.call(call.arguments())`. Step into
  `MethodToolCallback.call`: it parses the JSON into the method's parameters, invokes
  `ClaimTools.getClaim`, and turns the returned record into JSON.
- **Change and predict:** in `claims.json`, set CLM-1001's `status` to `SETTLED`. Predict:
  the answer rule only fires when the result says `WITH_ASSESSOR`, so no rule matches. Like a real
  model, the mock's answer depends on what the tool returned:

  ```
  No rule in P02Script matched.
    Newest message (TOOL): 'get_claim -> {"claimId":"CLM-1001",...,"status":"SETTLED",...}'
    Rules tried, in order:
      - "by id: ask for get_claim" when user says 'status of claim CLM-1001'
      ...
  ```

### Stage 2 - the full loop until end_turn

`ClaimStatusAgent.ask` runs `AgentLoop.run` on "Hi, it's priya.shah@example.com. What's happening
with my burst pipe claim?".

```
[loop] call 1: tool_use -> app runs 1 tool call(s)
  [app runs tool] get_policyholder(priya.shah@example.com)
[loop] call 2: tool_use -> app runs 1 tool call(s)
  [app runs tool] get_claim(CLM-1001)
[loop] call 3: tool_use -> app runs 1 tool call(s)
  [app runs tool] list_claim_documents(CLM-1001)
[loop] call 4: end_turn -> finished
history (9 messages):
  1. SYSTEM    You are the claim status assistant for Kestrel Mutual, ...
  2. USER      Hi, it's priya.shah@example.com. What's happening with my burst pipe claim?
  3. ASSISTANT "Let me look up your account." + tool calls [get_policyholder{"email":"priya.shah@example.com"}]
  4. TOOL      1 result(s) for [get_policyholder]
  5. ASSISTANT tool calls [get_claim{"claimId":"CLM-1001"}]
  6. TOOL      1 result(s) for [get_claim]
  7. ASSISTANT "Done, I've found your claim. Now let me check which documents we have." + tool calls [...]
  8. TOOL      1 result(s) for [list_claim_documents]
  9. ASSISTANT Your burst pipe claim CLM-1001 has been with the assessor since 10 December 2026, ...
TOTAL  4 model calls | tokens in=3495 out=119 | cost=$0.008180
```

Input tokens per call were 700, 808, 908 and 1079: the whole history is resent every time, and
tool results are the fastest-growing part (P5 trims them).

- **Breakpoint:** `AgentLoop.run`, on `toolCallingManager.executeToolCalls(prompt, response)`.
  Compare `history.size()` before and after: +2 every round.
- **Change and predict:** in `AgentLoop.run`, comment out `history = new ArrayList<>(executed
  .conversationHistory());`. Predict: the tools run, but the model never sees their results, so
  it asks for `get_policyholder` again and again. After 10 calls: `Agent did not finish within 10
  model calls`. Forgetting to append results turns an agent into an endless loop.

### Stage 3 - parallel tool calls and a failing tool

**3a** "What's happening with all my claims?": the two `get_claim` lookups don't depend on each
other, so they come in **one** reply. `ToolCallingManager` runs both and returns **one**
`ToolResponseMessage` with both results, in order, each carrying its call's id.

```
| reply: stop_reason=tool_use (TOOL_CALL)  rule="all claims: open both at once"
|   [TOOL_CALL] get_claim {"claimId":"CLM-1001"}  id=toolu_mock_0003
|   [TOOL_CALL] get_claim {"claimId":"CLM-1002"}  id=toolu_mock_0004
[loop] call 2: tool_use -> app runs 2 tool call(s)
  [app runs tool] get_claim(CLM-1001)
  [app runs tool] get_claim(CLM-1002)
+-- model call #3 ...
|   [TOOL_RESULT] get_claim -> {"claimId":"CLM-1001",...,"status":"WITH_ASSESSOR",...}
|   [TOOL_RESULT] get_claim -> {"claimId":"CLM-1002",...,"status":"SETTLED",...,"paidAmount":2150.00,...}
| reply: stop_reason=end_turn (COMPLETED)  rule="all claims: answer"
```

Three model calls instead of four.

**3b** "What is the status of claim CLM-1O01?" (letter O). `getClaim` throws
`IllegalArgumentException`. Spring AI catches it and sends the message as the tool result:

```
|   [TOOL_RESULT] get_claim -> No claim with id 'CLM-1O01'. Claim ids are CLM- followed by four digits, e.g. CLM-1001.
| reply: stop_reason=end_turn (COMPLETED)  rule="typo: react to the error"
answer: I couldn't find a claim numbered CLM-1O01. Could you check the number? ...
```

The exception message is written **for the model**: it says what was wrong and what a valid id
looks like. P3 turns this into structured errors (category, retryable, customer-safe text).

- **Breakpoint:** `DefaultToolCallingManager.executeToolCall`, on the
  `catch (ToolExecutionException ex)` line.
- **Change and predict:** in `AgentLoop`, build the manager with
  `ToolCallingManager.builder().toolExecutionExceptionProcessor(DefaultToolExecutionExceptionProcessor.builder().alwaysThrow(true).build()).build()`.
  Predict: stage 3b fails with a `ToolExecutionException` thrown out of `run`. One typo now
  fails the whole request instead of producing a polite question.

### Stage 4 - anti-patterns fail where the loop passes

All three naive loops get the stage 2 question:

```
[naive WHEN_REPLY_HAS_TEXT] stopped after call 1; 1 requested tool call(s) never ran
customer sees: Let me look up your account.

[naive WHEN_REPLY_SAYS_DONE] stopped after call 3; 1 requested tool call(s) never ran
customer sees: Done, I've found your claim. Now let me check which documents we have.

[naive AFTER_FIXED_CALLS] stopped after call 3; 1 requested tool call(s) never ran
customer sees: Done, I've found your claim. Now let me check which documents we have.
```

- *Has text:* the first reply had text **and** a tool call. Text is not a stop signal.
- *Says "done":* the word appeared mid-task; the final answer never says it at all.
- *Fixed count:* 3 calls is a guess about the task. This question needs 4, and the loop
  returned half a job **silently**, as if it were complete.

The correct loop finishes in 4 calls. The same limit of 3, used as a safety net, **throws**:
`Agent did not finish within 3 model calls.` A stuck model (SIMULATION: it re-asks for `get_claim`
forever) hits the default cap of 10 and throws too. A cap is for runaways; it must be loud.

**4e hard-coded vs model-driven:**

```
hard-coded, burst pipe question: Claim CLM-1001 (Burst pipe under the kitchen sink ...) is WITH_ASSESSOR since 2026-12-10. Documents on file: 4.
hard-coded, car question       : Claim CLM-1001 (Burst pipe under the kitchen sink ...) is WITH_ASSESSOR since 2026-12-10. Documents on file: 4.
agent loop, car question       : Your car claim CLM-1002 (the rear-end collision) was settled on 20 November 2026 ...
```

The fixed sequence assumes "the first claim is the one they mean"; for the car question that is
the wrong claim, and it reports it confidently.

- **Breakpoint:** `NaiveLoops.run`, on the `switch (rule)`. Watch `text` and
  `reply.hasToolCalls()` both be set on call 1.
- **Change and predict:** set `NaiveLoops.FIXED_CALLS = 4`. Predict: 4c now returns the right
  answer, so its assertion fails, and the capped `AgentLoop` no longer throws, so
  `assertThrows` fails. A fixed count "works" until the next question needs one more step.

### Stage 5 - the same scenario through ChatClient

`askWithChatClient` sends the same system text and the same tools with
`chatClient.prompt().system(..).user(..).tools(claimTools).call()`. The `ToolCallingAdvisor` runs
the loop inside `call()`:

```
call | hand-written loop          | ChatClient + ToolCallingAdvisor
  1  | tool_use msgs=2 in= 700 | tool_use msgs=2 in= 700
  2  | tool_use msgs=4 in= 808 | tool_use msgs=4 in= 808
  3  | tool_use msgs=6 in= 908 | tool_use msgs=6 in= 908
  4  | end_turn msgs=8 in=1079 | end_turn msgs=8 in=1079
ChatClient usage (summed over all rounds): in=3495 out=119
```

Identical requests, byte for byte (same token counts). Differences that matter:

| | Hand-written `AgentLoop` | ChatClient + `ToolCallingAdvisor` |
|---|---|---|
| Stop rule | stop reason (`TOOL_CALL` vs `COMPLETED`) | `chatResponse.hasToolCalls()` (configurable via `toolExecutionEligibilityChecker`) |
| What you get back | answer + the full 9-message history | one `ChatResponse`: final reply, usage summed over rounds |
| Intermediate steps | yours to log, store, inspect | hidden, unless an advisor inside the loop logs them (P1's order-0 advisor would) |
| Runaway protection | your cap throws `IllegalStateException` | `ToolCallLimits`: the breach comes back **as the reply** |
| Use it when | you need control: per-step guards, approvals, custom state (P4) | normal application code |

**5c:** with `maxCallsPerTool(3)` the stuck question ends after 4 model calls:

```
finish reason: toolCallLimitExceeded
reply text   : Tool call limit (3) exceeded for tool 'get_claim'. No further calls to this tool are allowed in this turn.
```

No exception. If you print `.content()` without checking the finish reason, the customer reads
an internal error message.

- **Breakpoint:** `ToolCallingAdvisor.adviseCall`, inside the `do { ... } while (isToolCall)`
  loop. It is the same loop as `AgentLoop.run`.
- **Change and predict:** set `ClaimStatusAgent.MAX_CALLS_PER_TOOL = 1` and send
  `P02Script.ALL_CLAIMS` in 5c. Predict: the second `get_claim` in the parallel reply breaches
  the limit, so the reply is the limit text. A limit that is too tight breaks legitimate parallel
  calls.

## Common mistakes and how the code avoids them

| Mistake | What goes wrong | Here |
|---|---|---|
| Stopping when the reply has text | A preamble ("Let me look that up") is shown as the answer; requested tools never run | Loop decides on `FinishReasonCategory` only (stage 4a) |
| Parsing "done" / "I'm finished" | Stops mid-task, or never stops | Same; 4b shows it failing |
| Iteration count as the stop rule | Half a job returned silently | Cap throws; 4c vs 4d |
| Not appending the tool-call message and results | Model repeats the same call forever | `conversationHistory()` always used; stage 2 experiment |
| Running only the first of several tool calls | Missing results; Claude's API rejects an unanswered `tool_use` | `ToolCallingManager` runs every call (stage 3a) |
| One result message per tool call | Claude expects all results of a reply together | One `ToolResponseMessage` per reply |
| Letting a tool exception crash the request | One bad input fails the whole conversation | Exceptions become tool results (stage 3b) |
| Vague error text ("error") | The model can't fix the input or explain it | Errors say what was wrong and what valid input looks like |
| Descriptions like "gets a claim" | The model guesses which tool and which input | Descriptions have what, input example, when not to use |
| Showing a `ToolCallLimitExceeded` reply to customers | Internal text leaks | Check `finishReason` (stage 5c) |
| Hard-coding a flow for open-ended questions | Wrong answer when the question changes | 4e; use workflows only for fixed-shape tasks |

## Real model vs this mock (SIMULATION notes)

- **SIMULATION: choosing the next tool.** A real model reads the tool descriptions and the
  results so far and decides. The mock follows a fixed track per question (`whenUserSays` ->
  `whenLastToolResultFrom` + `andUserAsked`). It moves on only when the expected tool result has
  arrived, which is why forgetting to append results breaks it the same way it breaks a real
  model. But the mock ignores descriptions: blank one out and the mock still "works". P3 adds a
  simulated description-based router to show that effect.
- **SIMULATION: picking the right claim.** For "my car claim" a real model reads the
  `get_policyholder` result and picks the MOTOR claim. The mock checks
  `andToolResultMentions("MOTOR")`.
- **SIMULATION: parallel calls.** Claude decides itself when calls are independent and may
  return several `tool_use` blocks in one reply. On Anthropic's API you can turn this off with
  `disable_parallel_tool_use` in `tool_choice`. The mock returns two calls because the rule says so.
- **SIMULATION: reacting to an error.** A real model reads the error text and decides what to
  do (ask the customer, retry with a fixed input, try another tool). The mock matches the
  phrase `No claim with id`.
- **SIMULATION: a stuck model.** Real models sometimes repeat a tool call (often when results
  are unhelpful or a goal like "until it is settled" can't be met in one turn). The mock's
  `stuck` rule repeats forever on purpose.
- **Wire format.** On Anthropic's API the tool calls are `tool_use` content blocks in the
  assistant message, and the results are `tool_result` blocks (with `tool_use_id`) that all go in
  the next user message. A `tool_result` can carry `is_error: true`; Spring AI's `ToolResponse`
  has no such flag, so the error is plain text (P3). Spring AI's Anthropic module does this
  mapping; the mock skips the wire entirely.
- **Text with tool calls.** Real Claude often writes a short sentence before its tool calls, and
  sometimes none. The mock does both, to show that text alone is not a stop signal.
- **Ids and tokens.** Real ids look like `toolu_01A09q...`; tokens come from the API's usage
  field. The mock's ids and chars/4 counts are only illustrative.

## What production would add

- A real provider behind the same `ChatModel` seam; the loop code does not change.
- Timeouts per tool, retries for transient failures, structured errors with an `isError` flag
  and retryability (P3).
- Authorisation: tools act for the signed-in customer and refuse other customers' claims (P12).
- Guards and human approval on tools that change things, such as payouts (P4), and idempotency
  keys (P3).
- Trimming large tool results before they enter the history; a token budget (P5).
- Running independent tool calls concurrently (Spring AI's default manager runs them one after
  another), with a per-turn time limit.
- Micrometer observations for every model and tool call instead of `System.out` (P13); a cost
  budget per conversation.
- Streaming the model's preamble ("Let me look that up") to the customer while tools run.
- Tuned `maxCallsPerTool` / `maxTotalToolCalls`, with a customer-safe message when they trip.

## Self-check questions

1. **What exactly does the model receive about `get_claim`, and what does it never see?**
   The name, the description and the JSON input schema generated from the parameters. It never
   sees the Java code, the fixtures, or anything about how the tool works inside.
2. **After a reply with two tool calls, what messages are appended to the history?**
   Two: the assistant message holding both tool calls, then one `ToolResponseMessage` with both
   results, each carrying its call's id.
3. **Why is `stop_reason` (or `hasToolCalls()`) the stop rule and not the reply's text?**
   A reply can contain text *and* tool calls. Text says nothing about whether work remains; the
   stop reason says whether the model is waiting for tool results (`tool_use`) or is finished
   (`end_turn`).
4. **A tool throws. What happens in `AgentLoop.run`, and why is that the right default?**
   `MethodToolCallback` wraps it in `ToolExecutionException`; the default exception processor
   returns its message as the tool result; the loop calls the model again, which can explain the
   problem or fix its input. One bad input should not fail the whole conversation.
5. **Why does `AgentLoop` throw when it hits its cap, instead of returning the last text?**
   Hitting the cap means something went wrong (a stuck model, a bug, a task far bigger than
   expected). Returning the last text would show a half-finished interim message as if it were the
   answer. A loud failure gets noticed, logged and fixed.

## Interview questions

1. **"Walk me through how tool calling works with an LLM API."**
   You send the conversation plus tool definitions (name, description, JSON schema). If the
   model wants data it replies with `stop_reason: tool_use` and one or more tool calls (id, name,
   JSON arguments). Your application validates and runs them, then sends the assistant message
   and the results (matched by id) back in the next request. Repeat until `end_turn`. The model
   never executes anything; the application owns execution, permissions and error handling. In
   Spring AI the loop is `ToolCallingManager` + your code, or ChatClient's `ToolCallingAdvisor`.
2. **"How do you know when an agent is done, and how do you stop a runaway agent?"**
   Done = the model ends its turn (`end_turn` / no tool calls), not text content or keywords.
   Runaways are caught by safety nets: a max number of model calls, per-tool and total call
   limits (Spring AI 2.1: `maxCallsPerTool`, `maxTotalToolCalls`), a cost or time budget. When
   one trips, fail visibly (exception, escalation, a safe message) and log the trace; never
   return a half-finished answer as if it were complete.
3. **"When would you use a fixed workflow instead of letting the model pick tools?"**
   When the steps are known and stable: high volume, strict latency or cost limits, compliance
   needs, easy testing. For example, a nightly "status changed" email. Use model-driven tool
   choice when requests vary and the path depends on what is found. Often you combine them: a
   fixed workflow with a model step inside it, or an agent whose risky tools are guarded by code.
