# P01 - Talking to a model

Use case: a claims FAQ assistant for the fictional insurer **Kestrel Mutual**
("How do I report a burst pipe?"). No tools yet: just requests, replies, history,
stop reasons and cost.

Run it: `mvn test -Dtest=P01*` (one stage: `mvn test -Dtest=P01BasicsTest#stage3*`)

## What you'll learn

- An LLM API call is **stateless**. Every request carries the system prompt and the
  whole conversation; your application owns and resends the history.
- The three **message roles** (system, user, assistant) and what belongs in each.
- **ChatModel** (Prompt in, ChatResponse out) vs **ChatClient** (fluent API with
  templates and advisors), and when to use which.
- How to read a reply: text, **stop reason**, **token usage**, and what to do when the
  stop reason is `max_tokens` or `refusal`.
- **Cost** = input tokens x input price + output tokens x output price, and why a long
  conversation gets more expensive every turn.

## The concept in 2 minutes

A model API is a pure function: messages in, one reply out. It remembers nothing between
calls. "Chat" is an illusion your application builds by sending everything again.

```
 YOUR APP (owns the history)                         MODEL API (remembers nothing)
 ---------------------------                         -----------------------------
 history = [user1, assistant1]
 new question = user2
      |
      |  Prompt = system + user1 + assistant1 + user2
      |           + options (model, maxTokens, stopSequences)
      +-------------------------------------------------->  reads ALL of it,
      |                                                     writes ONE reply
      |  ChatResponse = text + stop_reason + usage(in, out)
      <--------------------------------------------------+
      |
 check the stop reason BEFORE using the text:
   end_turn / stop_sequence -> show it; append user2 + reply to history
   max_tokens               -> cut off: resend with the partial reply + "please continue"
                               (or raise maxTokens)
   refusal                  -> discard the (empty or partial) text; show a safe fallback
   tool_use                 -> the model wants a tool run (P2)
```

**Roles.** `system` = the rules: persona, scope, tone, limits ("never promise cover").
`user` = what the customer typed. `assistant` = what the model said earlier; you send
those back so the model sees its own previous answers.

**Options.** `model` picks the model (and the price). `maxTokens` caps the OUTPUT of one
reply; it is not a budget for the conversation. `stopSequences` end the reply early at a
string you choose. `temperature` controls randomness on providers that support it.
Current Claude models accept only the default, and from API version 2026-10-21 any
`temperature`, `top_p` or `top_k` returns HTTP 400. That is why `Settings.temperature`
defaults to `null` (not sent). Spring AI keeps the option because other providers use it.

**Tokens and cost.** Models read and write tokens (pieces of words, very roughly 4
characters of English). Input tokens = everything you send, the whole history included,
on every call. Output tokens cost 5x more than input on every Claude tier. The context
window (1M tokens on current Claude models) limits input plus output for one call.

**Advisors** are interceptors around every ChatClient call, like servlet filters around a
request. Code before `chain.nextCall(request)` sees the request; code after it sees the
reply.

```
chatClient.prompt()...call()
  -> ToolCallingAdvisor   (order HIGHEST_PRECEDENCE+300, added automatically)
     -> LoggingAdvisor    (order 0, ours: prints request, reply, token totals)
        -> ChatModelCallAdvisor (always last) -> chatModel.call(prompt) -> MockChatModel
```

## How it maps to Spring AI 2.1

Every class and method below was checked against the Spring AI **2.1.0** source jars
(Spring Boot 4.2.0).

| Concept | Spring AI 2.1 | In this project |
|---|---|---|
| The model seam | `ChatModel.call(Prompt) -> ChatResponse`; `getOptions()` gives defaults | `core/MockChatModel` |
| A request | `Prompt` = `List<Message>` + `ChatOptions` | `FaqAssistant.askWithChatModel` |
| Roles | `SystemMessage`, `UserMessage`, `AssistantMessage` (`ToolResponseMessage` in P2) | all stages |
| A reply | `ChatResponse` -> `Generation` -> `AssistantMessage` + `ChatGenerationMetadata` | stage 1 |
| Stop reason | `getFinishReason()` (raw, e.g. `max_tokens`) and `getFinishReasonCategory()` (`COMPLETED`, `TRUNCATED`, `TOOL_CALL`, `FILTERED`, `OTHER`) | `FaqAssistant.chat` |
| Usage | `ChatResponseMetadata.getUsage()` -> `getPromptTokens()`, `getCompletionTokens()` | `AgentTracer`, `CostCalculator` |
| Options | `ChatOptions.builder().model().maxTokens().temperature().stopSequences()`; `ToolCallingChatOptions` adds tools | `FaqAssistant.Settings` |
| Templates | `PromptTemplate` / `SystemPromptTemplate` with `StTemplateRenderer` (`{variable}`) | `prompts/v1/faq-system.st` |
| Fluent API | `ChatClient.builder(model).defaultAdvisors(..).build()`, then `.prompt().system(..).messages(..).user(..).options(..).call().content()` or `.chatResponse()` | `FaqAssistant.ask`, `send` |
| Interceptors | `CallAdvisor.adviseCall(ChatClientRequest, CallAdvisorChain)`; built-in `SimpleLoggerAdvisor`, `ToolCallingAdvisor` | `LoggingAdvisor` |

**ChatModel or ChatClient?** Use **ChatClient** in application code: templates, advisors
(logging, memory, retrieval, the tool loop) and `.content()` / `.entity()` come for free.
Drop to **ChatModel** when you need full control of every message and option, e.g. the
hand-written agent loop in P2, or a unit test of the model seam.

Things that changed in 2.x and matter here:
- `ChatClient` **auto-registers a `ToolCallingAdvisor`** on every call. It only runs the
  tool loop when the prompt's options are `ToolCallingChatOptions`, so
  `MockChatModel.getOptions()` returns that type. (`ToolCallAdvisor` is deprecated in
  favour of `ToolCallingAdvisor`.)
- `ChatModel.getDefaultOptions()` is deprecated; use `getOptions()`.
- `FinishReasonCategory` maps provider strings (`end_turn`, `stop`, `length`,
  `max_tokens`...) to portable categories. `GuardrailRefusal` is Spring AI's own refusal
  marker; it is also categorised `FILTERED`.
- `AssistantMessage` is built from parts (text, tool calls, reasoning). Use
  `AssistantMessage.builder().content(..).toolCalls(..)`.

Files for P1:
- `core/MockChatModel` - the fake model (rules, stop reasons, usage)
- `core/MockRule` - the rule DSL
- `core/Tokens` - chars/4 token estimate (P5's token budget reuses it)
- `core/CostCalculator` - prices per model
- `core/AgentTracer` - prints each call
- `p01_basics/FaqAssistant`, `LoggingAdvisor`, `P01Script`
- `prompts/v1/faq-system.st`

Two deviations from the plan: `CostCalculator` lives in `core/` because `AgentTracer`
(core) and later projects need it, and `Tokens` was split out of the mock to keep classes
short.

## Stage walkthrough

### Stage 1 - ChatModel directly

`FaqAssistant.askWithChatModel` builds a `Prompt` by hand (system + user + options) and
calls `chatModel.call(prompt)`.

```
+-- model call #1 ---------------------------------------- mock-sonnet
| messages sent: 2
|   [SYSTEM] You are a claims FAQ assistant for Kestrel Mutual. Answer in under 120 words.
|   [USER] How do I report a burst pipe?
| options: maxTokens=400 temperature=null stopSequences=null
| reply: stop_reason=end_turn (COMPLETED)  rule="burst pipe"
|   [ASSISTANT] Sorry to hear about the burst pipe! Here's what to do: / 1. Turn off the water ...
| tokens: in=28 out=84  cost=$0.000896
+----------------------------------------------------------------------
stop reason: end_turn -> category COMPLETED
usage      : input=28 output=84 total=112
```

It then sends an unscripted question; the mock fails loudly with the newest message and
every rule it tried:

```
No rule in P01Script matched.
  Newest message (USER): 'What's the weather in Leeds?'
  Rules tried, in order:
    - "decline fraud" when user says 'fake a police report'
    - "burst pipe, formal tone" when user says 'burst pipe' and system says 'Tone: formal'
    ...
```

- **Breakpoint:** `MockChatModel.call`. Inspect `prompt.getInstructions()` (2 messages)
  and `prompt.getOptions()` (a plain `ChatOptions`; no ChatClient involved).
- **Change and predict:** ask "My boiler is leaking" instead. Predict: the error above.
  Add `rule("boiler").whenUserSays("boiler").thenAnswer("...")` to `P01Script` and it passes.

### Stage 2 - ChatClient with a prompt template

`FaqAssistant.ask` passes the template file and two variables to ChatClient; ChatClient
renders it, merges our options over the model's defaults and calls the model.

```
rendered system prompt (friendly):
You are the claims FAQ assistant for Kestrel Mutual, a motor and home insurer.
...
- Tone: friendly and plain-spoken.
friendly reply: Sorry to hear about the burst pipe! Here's what to do: ...
formal reply  : Please take the following steps: ...
```

The test asserts that no `{insurer}`/`{tone}` placeholders reach the model and that
`maxTokens` is 400: our option overrode the model default of 1024.

- **Breakpoint:** `MockChatModel.call` again. The system message is already rendered, and
  the options are a `ToolCallingChatOptions` (the model's defaults merged with ours).
  Step through Spring AI's `DefaultChatClientUtils.toChatClientRequest` to watch the
  rendering.
- **Change and predict:** in `FaqAssistant.systemPrompt`, delete `.param("tone", ...)`.
  Predict: `IllegalStateException: Not all variables were replaced in the template.
  Missing variable names are: [tone].` Now delete **both** params. Predict: **no
  exception**. ChatClient only renders a template when it has parameters, so the raw
  `{insurer}` text goes to the model and the `doesNotContain` assertion catches it.

### Stage 3 - multi-turn needs history

`FaqAssistant.chat` sends `system + history + new user message` and then appends the user
message and the reply to `history`.

```
+-- model call #2 ---------------------------------------- mock-sonnet
| messages sent: 4
|   [SYSTEM] You are the claims FAQ assistant for Kestrel Mutual, ...
|   [USER] How do I report a burst pipe?
|   [ASSISTANT] Sorry to hear about the burst pipe! Here's what to do: ...
|   [USER] How long does that take?
| reply: stop_reason=end_turn (COMPLETED)  rule="timeline, 'that' = burst pipe"
| tokens: in=228 out=43  cost=$0.000886
...
STAGE 3b - the same follow-up WITHOUT history: 'that' cannot be resolved
| reply: ... rule="timeline, 'that' unknown"
without history: Happy to help with timings. Which process do you mean: ...
```

Input tokens went from 138 to 228 even though the second question is shorter: the
history is billed again on every call.

- **Breakpoint:** `FaqAssistant.send`. Watch `earlierMessages` grow from 0 to 2 messages.
- **Change and predict:** in `send`, replace `.messages(earlierMessages)` with
  `.messages(List.of())`. Predict: stage 3 gets "Which process do you mean?". Stage 4a
  then fails with "No rule matched": the "continue" request alone doesn't say what to
  continue.

### Stage 4 - stop reasons and cost

**4a max_tokens.** With `maxTokens=60` (about 240 characters) the 509-character storm
guide needs three calls. `chat()` sees category `TRUNCATED`, sends the partial answer
back as an assistant message plus "Please continue exactly where you stopped.", and
stitches the parts. The request ends with a **user** message: current Claude models
reject a request that ends with an assistant message (no "prefill").

```
| reply: stop_reason=max_tokens (TRUNCATED)  rule="storm guide"
| reply: stop_reason=max_tokens (TRUNCATED)  rule="storm guide, continued"
| reply: stop_reason=end_turn (COMPLETED)  rule="storm guide, continued"
stitched answer after 3 calls: After storm damage to your roof: 1. Make sure ...
```

**4b refusal.** The reply has stop reason `refusal` and only a fragment ("Police reports
are"). The customer sees `REFUSAL_FALLBACK`; nothing goes into history.

**4c stop_sequence.** `stopSequences(["\n\n"])` ends the reply at the first blank line:
just the numbered steps, without the closing paragraph.

**4d cost.**

```
call #1 max_tokens    in= 142 out=  60  $0.000884
call #2 max_tokens    in= 213 out=  60  $0.001026
call #3 end_turn      in= 273 out=   8  $0.000626
call #4 refusal       in= 141 out=   5  $0.000332
call #5 stop_sequence in=   8 out=  65  $0.000666
TOTAL  5 model calls | tokens in=777 out=198 | cost=$0.003534
same tokens on mock-haiku: $0.000177
```

The continuation calls cost more each time because the partial answer is resent as input.

- **Breakpoint:** `FaqAssistant.chat` inside the `while` loop, and the `max_tokens` cut in
  `MockChatModel.buildResponse`.
- **Change and predict:** set `withMaxTokens(20)`. Predict: 4 calls, then
  `IllegalStateException: Answer still cut off after 3 continuations`. The cap is a safety
  net that raises an error, not the normal stop rule. Set it to 400: one call, `end_turn`,
  and the `containsExactly` assertion fails.

### Stage 5 - a custom advisor

`LoggingAdvisor` prints the request before `chain.nextCall(...)` and the reply after it,
with running token totals that match the tracer's.

```
[LoggingAdvisor] >>> request #2 with 4 messages
[LoggingAdvisor]     SYSTEM: You are the claims FAQ assistant for Kestrel Mutual, ...
[LoggingAdvisor]     USER: How do I report a burst pipe?
[LoggingAdvisor]     ASSISTANT: Sorry to hear about the burst pipe! ...
[LoggingAdvisor]     USER: How long does that take?
+-- model call #2 ---------------------------------------- mock-sonnet
...
[LoggingAdvisor] <<< reply (end_turn): For a burst pipe claim, an assessor usually ...
[LoggingAdvisor]     this call in=228 out=43 | running total in=366 out=127
```

The tracer's block is printed *between* the advisor's ">>>" and "<<<" lines: the model
call happens inside `chain.nextCall`.

- **Breakpoint:** `MockChatModel.call`, then read the call stack: `ToolCallingAdvisor` ->
  `LoggingAdvisor` -> `ChatModelCallAdvisor` -> `MockChatModel`.
- **Change and predict:** in stage 5, build the assistant with `withMaxTokens(60)` and
  ask the storm question. Predict: `logging.calls()` is 3. Each continuation is a
  separate ChatClient call, so it passes through the advisor again.

## Common mistakes and how the code avoids them

| Mistake | What goes wrong | Here |
|---|---|---|
| Not resending history | Follow-ups like "that" can't be resolved | `chat()` always sends `history` (stage 3) |
| Reading text without checking the stop reason | A cut-off answer is shown as complete; a refusal fragment reaches the customer | `chat()` branches on `FinishReasonCategory` first |
| Continuing with an assistant "prefill" | Current Claude models return 400 for a request ending in an assistant message | The continuation ends with a user message |
| Continuing forever | Endless calls and cost | `MAX_CONTINUATIONS` throws |
| Prompts as long strings in code | Hard to review, version and test | `prompts/v1/faq-system.st` + params |
| A forgotten template variable | Exception, or with no params at all the raw `{insurer}` is sent | Stage 2 asserts no placeholders remain |
| Sending `temperature` to current Claude models | HTTP 400 | `Settings.temperature` defaults to `null` |
| Treating `maxTokens` as a cost control | Answers get cut mid-sentence | Set it to fit the answer; control cost with model choice and shorter prompts |
| Matching provider strings everywhere | Code breaks when the provider changes | Uses `FinishReasonCategory`. Note that `TRUNCATED` also covers `model_context_window_exceeded`, where continuing won't help; the cap catches it |
| Keeping a refused exchange in history | Later turns may be declined too | Refusals are not stored |

## Real model vs this mock (SIMULATION notes)

- **SIMULATION: tone.** A real model rewrites its style to follow "Tone: formal". The mock
  picks a pre-written variant (`andSystemSays("Tone: formal")`). It can only show that the
  rendered system prompt reaches the model, not how well a model follows it.
- **SIMULATION: resolving "that".** A real model uses the earlier turns to understand
  "that". The mock checks `andHistoryMentions("burst pipe")`. The point, that the meaning
  is only there if you resend it, holds for both.
- **SIMULATION: refusal.** Real refusals come from the model or Anthropic's safety
  classifiers, arrive as HTTP 200 with `stop_reason: "refusal"`, empty or partial content,
  and an informational `stop_details.category`. The mock refuses on a keyword so the code
  path can be exercised.
- **Tokens.** The mock uses chars/4. Real tokenizers differ per model, and real usage is
  exact and reported by the API. All costs here are illustrative.
- **max_tokens continuation.** The mock joins parts perfectly. A real model may repeat or
  rephrase a few words at the seam, so check stitched output.
- **Determinism.** The mock gives the same answer every time and ignores `temperature`. A
  real model can word the same answer differently on every call.
- **Stop sequences.** Same idea. The real API also tells you which sequence matched.

## What production would add

- A real provider (e.g. `spring-ai-starter-model-anthropic`) behind the same `ChatModel`
  seam, with the API key from a secret store.
- Retries with backoff for 429/529, timeouts and a fallback model (P13). For refusals,
  Anthropic's server-side `fallbacks` option or a client-side fallback.
- Streaming for long answers, so customers see text as it is written.
- Conversation storage per customer (Session API, P5) instead of an in-memory list, with
  trimming or compaction before the context window fills.
- Prompt versions rolled out only after an evaluation run (P9), not by editing a file.
- Micrometer observations and dashboards instead of `System.out` (P13).
- Cost tracking per conversation and per customer, with budgets; exact token counts from
  the provider's token-counting endpoint for pre-call checks.
- Input and output guardrails and PII redaction (P12).

## Self-check questions

1. **What exactly does the second request in stage 3 contain, and why?**
   System prompt, user 1, assistant 1 and user 2. The API is stateless; the only way the
   model knows what "that" refers to is if those earlier messages are in the request.
2. **What does `maxTokens` limit, and what happens when it is hit?**
   The output of one reply. The reply stops mid-text with stop reason `max_tokens`
   (category `TRUNCATED`). Raise the limit, or send the partial text back and ask the
   model to continue.
3. **Why does `FaqAssistant` branch on `FinishReasonCategory` rather than the raw string,
   and when is that not enough?**
   Categories are portable across providers (`length`, `max_tokens` -> `TRUNCATED`). But
   `TRUNCATED` also covers "context window exceeded", where continuing cannot help, so a
   cap or a raw-string check is still needed.
4. **On a refusal, what does the customer see and what is stored?**
   The safe fallback text. Nothing is stored: the partial output is untrustworthy, and
   resending the declined exchange makes later turns likely to be declined too.
5. **Why does the advisor in stage 5 see every model call, and when would it see fewer?**
   Order 0 places it inside the auto-registered `ToolCallingAdvisor`, right before the
   model call, so it sees each round trip. With an order lower (earlier) than
   `HIGHEST_PRECEDENCE + 300` it would wrap the whole tool loop and see one call per
   user request (visible from P2 on).

## Interview questions

1. **"Our chatbot forgets what the customer said two messages ago. Why?"**
   LLM APIs are stateless; each call sees only the messages sent with it. The application
   must store the conversation and resend it (or a summary) every time. In Spring AI that
   is your own message list, a memory advisor, or the Session API. Then manage growth:
   trim old turns or tool output, and summarise when the context gets long.
2. **"How do you estimate and control the cost of an LLM feature?"**
   Cost = input tokens x input price + output tokens x output price, read from the usage
   in every response. In chat, input grows each turn because history is resent. Levers:
   pick the cheapest model that passes your evals (tiering), keep prompts and history
   short, cache stable prefixes, cap output sensibly, batch offline work, and track cost
   per conversation with a budget guard.
3. **"How do you handle a reply that was cut off or refused?"**
   Check the stop reason before using the content. `max_tokens`: continue with a follow-up
   user message (no prefill on current Claude models) or raise the limit, with a cap on
   attempts. `refusal`: discard any partial text, show a safe fallback, log the category,
   and optionally retry on a fallback model. Never show partial content as a full answer.
