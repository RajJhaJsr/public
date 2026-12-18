# Project 1 — Detailed implementation tutorial

## Architecture and execution responsibilities

| Component | Receives | Produces / responsibility |
|---|---|---|
| AgentLab | Stage number | Prompt, scoped ToolCallbacks, choice of loop |
| ChatModel (StubChatModel) | Prompt + options + prior results | ChatResponse containing Generation, AssistantMessage and finish metadata |
| ManualAgent / ToolCallingAdvisor | Raw response | Continue, invoke manager, or stop |
| ToolCallingManager | Prompt + tool requests | ToolExecutionResult with updated history |
| ToolCallback | JSON arguments | Deserialized Java invocation, serialized result |
| BankingTools | Validated fixture IDs | Read-only business values |

Data flow: user question → model → tool request → manager → Java tool → tool result → updated prompt → model → final answer. The model never directly executes a Java function. The application's loop is not a business workflow with a predetermined order of tools.

## Stage 1.1 — Fundamentals

**Problem:** Understand the abstraction before introducing agent behavior. A model consumes messages rather than a persistent conversation automatically.

**Implementation:** `AgentLab.run("1.1")` builds a Prompt with SystemMessage (behavior instructions) and UserMessage (task), calls `StubChatModel.call(Prompt)`, and repeats via `ChatClient.builder(model).build().prompt().system(...).user(...).call().content()`.

| Spring AI type | Meaning |
|---|---|
| ChatClient | Fluent request facade; applies advisors and calls model |
| ChatModel | Provider adapter contract; raw model call |
| Prompt | Message history + runtime model options |
| Message | Role-specific message |
| ChatResponse | Collection of generations and response metadata |
| Generation | Assistant output plus generation metadata |
| AssistantMessage | Text and/or tool calls |

Expected: both calls produce the same scripted greeting; no tools execute. In Spring AI 2.1 the normalized finish reason is `COMPLETED` and the stub emits raw `end_turn`.

**Exercise:** Change the user message and observe that the greeting remains unchanged. A stub is not inference. Test: `directAnswerWithoutTools`.

## Stage 1.2 — StubChatModel

**Problem:** Paid models are nondeterministic and introduce latency, network failures and cost. A reproducible model boundary lets you test the application independently.

`StubChatModel` accepts `Function<Prompt, ChatResponse>`. `call` captures the input prompt, runs the script, captures the response. `getOptions()` returns ToolCallingChatOptions so ChatClient can merge explicit tools into the request. `stream()` emits one whole response as a teaching convenience, not token deltas. `Scenarios` holds separate scripts so the manual loop does not contain domain-specific tool selection logic.

Expected: one user prompt, one assistant generation, no external requests. The stub itself deliberately stores per-run trace state; create a new one for every scenario. Never share this mutable stub or its fixture tools across concurrent requests.

**Exercise:** Add a script with a different text response and use the same loop unchanged. A live provider can replace the model boundary but requires separate end-to-end evaluations.

## Stage 1.3 — Local tools

**Problem:** Models do not know current account balances or payment state.

`BankingTools` has `@Tool` methods and descriptive `@ToolParam`s. `ToolCallbacks.from(bank)` builds real method callbacks. The stage invokes the balance callback directly with JSON before introducing a model-driven request. The compiler's parameter metadata is enabled in the POM so schema fields retain Java parameter names.

| Tool | Argument | Returns |
|---|---|---|
| get_primary_account | customerId (CUS-001 / CUS-002) | ACC-100 / ACC-200 |
| get_account_balance | accountId | availableAmount, currency, accountId |
| get_payment_status | paymentId (PAY-900) | SETTLED |

Expected balance result includes 12500 INR. This call does not go through an LLM. Unknown IDs throw an exception. In production validate identity, authorization, tenant scope and data at the tool boundary, not by prompt alone. Test: `definitionsIncludeSchemaAndBoundary` and tool execution tests in later stages.

## Stage 1.4 — Definitions and JSON schemas

**Problem:** Ambiguous names or weak descriptions make selection unreliable; invalid arguments cause tool failures.

`ToolCallback.getToolDefinition()` exposes name, description, and input schema. Stage 1.4 prints each actual generated JSON schema. Inspect the properties, required parameters and string types. An illustrative request for the balance callback is `{"accountId":"ACC-100"}`. The callback converts the JSON into Java method parameters and converts the return value to a model-readable result.

Descriptions explain purpose, accepted ID formats, examples and exclusions. The schema defines structural shape; it does not guarantee that ACC-999 exists or that the user is authorized. In real integrations implement both semantic validation and access control. Do not treat schema generation as universal provider-side strict validation.

**Exercise:** Remove the parameter description and inspect the schema difference. Test: `definitionsIncludeSchemaAndBoundary`.

## Stage 1.5 — Raw tool requests

**Problem:** Distinguish a request to call a tool from actually invoking it.

`StubChatModel.tools(...)` builds an AssistantMessage with a list of `AssistantMessage.ToolCall` records, each with id, type, name and JSON arguments. It sets raw finish reason `tool_use` and normalized category `TOOL_CALL`. The model is called directly with `ChatModel.call`; `ChatResponse.hasToolCalls()` should be true, while the bank invocation list is empty.

Example tool request: id=b1, name=get_account_balance, arguments={"accountId":"ACC-100"}. The assistant may also emit text such as "I will check the balance". That text does not mean the turn has completed.

**Exercise:** Breakpoint at `StubChatModel.tools` and inspect the Generation in IntelliJ. Test: `rawModelDoesNotExecuteTools`.

## Stage 1.6 — Manual agentic loop

**Problem:** The application must fulfill requested tool calls and return their results until model completion. The next model call must see both the assistant request and its matching tool result, not merely a new user message.

`ManualAgent.run` uses real `ToolCallingManager.executeToolCalls(prompt,response)`. The manager resolves the registered callback, invokes it, and returns `ToolExecutionResult.conversationHistory()`. The next Prompt is built from this history with the same options. The application handles finish categories, `returnDirect()`, allowed tool names, duplicate IDs and budgets. It does not parse assistant prose to decide completion.

Core idea (simplified; full implementation includes failure handling):

```java
ChatResponse response = model.call(prompt);
while (response.hasToolCalls()) {
    ToolExecutionResult result = manager.executeToolCalls(prompt, response);
    if (result.returnDirect()) break;
    prompt = new Prompt(result.conversationHistory(), prompt.getOptions());
    response = model.call(prompt);
}
```

Expected normal trace:

| Turn | Input messages | Response | Tool effects |
|---|---|---|---|
| 1 | SYSTEM, USER | text + b1 tool request | balance called once |
| 2 | SYSTEM, USER, ASSISTANT(tool b1), TOOL(result b1) | end_turn; 12500 INR | none |

Outcome: COMPLETED, 2 model calls, 1 tool call. `StubChatModel.result` verifies assistant request/result ID correlation. The manual loop includes the final assistant message in the outcome history. `RETURN_DIRECT` is a separate outcome: the tool result already resides in history and the next model call is skipped. None of this project's normal tools uses returnDirect.

Test: `manualLoopPreservesAssistantRequestAndToolResult`. Exercise: set a breakpoint before/after manager invocation and inspect `prompt.getInstructions()`.

## Stage 1.7 — Automatic advisor loop

**Problem:** Most applications should not maintain a custom loop merely for executing tools. Spring AI 2.x moved automatic execution into an advisor instead of the provider model implementation.

`AgentLab.automatic` explicitly registers `ToolCallingAdvisor.builder().toolCallingManager(manager).build()` via `defaultAdvisors`. Explicit callbacks are supplied per request. The advisor performs the recursive model/manager lifecycle, managing conversation history inside the loop. ChatClient also auto-registers an advisor when one is not explicitly present; the explicit ToolAdvisor prevents a second one being installed.

Expected: same two model calls, one business tool invocation, and balance in the final response. The trace shows that the stub receives the next prompt with request/result history. Test: `automaticAdvisorExecutesAndReturnsHistoryToModel`.

| Manual | Advisor |
|---|---|
| More control over stopping, status, custom budgets | Less application code; native lifecycle |
| Useful for framework learning or specialized orchestration | Prefer for routine production tool calling |
| Own history and error semantics | Configure advisor/manager and check final metadata |

Do not use the removed Spring AI 1.x `internalToolExecutionEnabled` option. For raw model calls no advisor is involved. For ChatClient user-controlled execution opt out of its auto-advisor; this project instead uses raw ChatModel for the manual loop.

## Stage 1.8 — Multiple and dependent calls

**Problem:** A request may need more than one tool, either with data dependencies or independent arguments.

| Scenario | Model turns | Tool calls | Expected result |
|---|---:|---:|---|
| CUS-002 primary balance | 3 | 2 | ACC-200, 7300 INR |
| ACC-100 balance + PAY-900 payment | 2 | 2 | 12500 INR, SETTLED |

`Scenarios.sequential` first asks for `get_primary_account`, checks the real result and builds the next tool arguments from its account ID. `Scenarios.multiple` emits two calls in one AssistantMessage; both results are returned to the model with their respective IDs. Multiple requests in one model response do not imply concurrent Java execution. This project does not launch parallel tool threads; concurrency is introduced in later workflow projects.

Tests: `sequentialCallsDependOnPriorResult`, `multipleCallsInOneResponse`. Exercise: change the CUS-002 fixture to ACC-100, rerun the scenario and observe the second request and final balance change. Restore the fixture before running tests.

## Stage 1.9 — Tool description quality and boundaries

**Problem:** `check_status` and `lookup_status` both say "Check banking status". For a payment status request, the model might choose the account status tool.

Stage 1.9 explicitly scripts an incorrect route using AmbiguousTools, then scripts the correct route with the improved BankingTools definitions. Compare generated schemas and outputs. This demonstrates the shape and consequences of misrouting, NOT an experiment that proves the revised descriptions improve an actual model's accuracy.

| Poor design | Better design |
|---|---|
| check_status: Check banking status | get_payment_status: track PAY-prefixed payment IDs only |
| lookup_status: Check banking status | get_account_balance: available funds for ACC-prefixed account IDs only |
| Generic identifier | Distinct customer, payment, account ID parameters |
| System prompt: always use check_status on 'status' | Describe intent and scope without keyword override |

Keep descriptions purpose-specific, explicit about accepted inputs/outputs, examples and when to use another tool. Avoid giant multipurpose tools with overlapping roles. A generic API could be split into customer resolution, balance query and payment query. Enforce scoped registration separately; descriptions do not authorize calls.

Test: `scriptedAmbiguityAndImprovedBoundary`. For real model quality measurement, create a labeled suite of ambiguous and clear queries and measure correct tool choice and argument accuracy over repeated runs. That evaluation is intentionally not included in this stub-only lab.

## Stage 1.10 — Termination and execution budgets

**Problem:** A model can emit malformed tool requests, repeat a tool endlessly, or stop for reasons other than successful completion. Do not use arbitrary loop counts as success conditions.

| Situation | Manual behavior |
|---|---|
| Completed, no tool calls | COMPLETED |
| Tool call with proper finish category | Execute, append history, continue |
| Missing calls but tool-call or truncated finish category | INCOMPLETE |
| Tool calls with inconsistent finish category | INVALID_RESPONSE |
| Unregistered tool / duplicate or missing ID | TOOL_REJECTED before execution |
| Tool/model/time budget exceeded | BUDGET_EXCEEDED (not success) |
| Runtime exception | FAILED, unless manager returns error result |
| Direct-return tool | RETURN_DIRECT |

Manual Budget defaults: 8 model calls, 12 admitted tool calls, 10 seconds elapsed. Stage 1.10 demonstrates a smaller budget (4 model calls, 2 tool calls, 5 seconds). A budget abort does not roll back earlier calls. Batch admission checks all call IDs and names before execution. The count tracks admitted attempts, not successful side effects. Time checking is cooperative between blocking operations; it cannot interrupt a hung network call. Real production code also needs provider HTTP connect/read deadlines, per-tool deadlines, cancellation, bounded retries, circuit breakers, idempotency for write operations and spend/token accounting.

`ToolCallingManager` also supports native per-tool and total tool limits. The final demo configures both to 2 and lets the advisor return the limit-exceeded finish reason. An advisor returning a ChatResponse does not itself establish successful completion; inspect finish metadata. Provider limits can also produce `TRUNCATED`, `FILTERED` or other incomplete outcomes. Human confirmation and approval pauses are later projects.

Tool exceptions may be transformed by the manager into tool error text instead of thrown. The invalid-account script uses a non-fabricating response; full structured business error semantics belong to Project 2. Avoid logging raw exception details to end users in production.

Expected manual outcomes in stage 1.10: runaway -> BUDGET_EXCEEDED after two tool attempts; unknown transfer tool -> TOOL_REJECTED; invalid account -> explanatory response or FAILED; truncated -> INCOMPLETE; valid balance -> COMPLETED. Tests cover these paths plus duplicate IDs, model failures and advisor limits.

## Certification mapping

| Task | Knowledge / skill | Stage(s) |
|---|---|---|
| 1.1 | Tool-use lifecycle and finish reason | 1.5–1.7, 1.10 |
| 1.1 | Append assistant tool requests + results to context | 1.6–1.8 |
| 1.1 | Distinguish model-driven selection from hardcoded sequences | 1.2, 1.6, 1.8 (scripted simulation) |
| 1.1 | Don't parse text or treat iteration cap as successful completion | 1.6, 1.10 |
| 2.1 | Descriptions, examples, input format, exclusions | 1.3–1.4, 1.9 |
| 2.1 | Overlap and misrouting; rename and split tools | 1.9 |
| 2.1 | System prompt keyword-sensitive instructions | 1.9 |

## Reference material

- Spring AI 2.1 release: https://spring.io/blog/2026/11/20/spring-ai-2-1-0-GA-available-now/
- Raw ChatModel loop: https://docs.spring.io/spring-ai/reference/api/tools/chatmodel-tool-calling.html
- Advisor: https://docs.spring.io/spring-ai/reference/api/tools/tool-calling-advisor.html
- Tool calling: https://docs.spring.io/spring-ai/reference/api/tools.html
- ChatClient / finish reasons: https://docs.spring.io/spring-ai/reference/api/chatclient.html
- 2.1 Javadocs: https://docs.spring.io/spring-ai/docs/2.1.x/api/
