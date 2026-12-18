# P04 - Guardrails, escalation and handoff

Use case: payouts and customer escalations. The P03 tools work; now we make sure money moves
only when the rules say so, and that a person takes over when one is needed.

Run it: `mvn test -Dtest=P04*` (one stage: `mvn test -Dtest=P04GuardrailsTest#stage3*`)

## What you'll learn

- A rule in the prompt ("always verify before paying") is followed **most of the time**. Rules
  about money, compliance or safety are **enforced in code**: a prerequisite gate, a before-tool
  hook that can block or redirect, and plain-Java policy rules.
- An **after-tool hook** cleans results before the model reads them: one date format, named
  status codes. Code knows each source's format; the model would have to guess.
- **Human approval** with Spring AI 2.1's own API: a `ToolCallConfirmationPolicy` pauses the run
  *before* the payout runs, the run is saved as `PENDING_APPROVAL`, an adjuster decides, and the
  run resumes from the saved state. Every decision goes into an **audit log**.
- **When to escalate**: at once when the customer asks for a human; when the request is outside
  policy; when there is no progress. Not just because the customer is angry. Sentiment scores and
  the model's self-reported confidence are poor signals. If several customers match, ask; never guess.
- A message with **several issues** is investigated in one round (parallel tool calls) and answered
  in one reply; a **handoff summary** lets an adjuster act without reading the chat.

## The concept in 2 minutes

In P03 a payout tool checked its own business rules (claim approved, amount not above the claim).
But some rules are about the **conversation**, not the claim: "was this person verified *in this
chat*?", "did we check coverage *first*?", "is this amount one the agent may pay *at all*?".
Writing them in the system prompt helps the model plan, but a model is probabilistic: under an
unusual phrasing it can skip a step. For money, "usually" is a bug.

So we wrap the tools. The model sees the same names and descriptions; every call now goes
through code that can say no:

```
 customer: "Grace Adeyemi, NE1 4XF. Please pay my approved claim CLM-1009."
     |
     v
 model --tool_use: approve_payout{CLM-1009, 7500}--> PayoutAgent loop
                                                        |
                                  ToolCallingManager ---+--- ToolCallConfirmationPolicy (PayoutPolicy)
                                   |                         "1,000 < amount <= 5,000?" -> PAUSE
                                   |                          (throws before ANY tool runs;
                                   |                           ApprovalStore saves the run)
                                   v
                              ToolGuard  (one per conversation)
                     BEFORE   1. prerequisites: verified? coverage checked?   -> VALIDATION "do X first"
                              2. verified person owns the claim?             -> PERMISSION
                              3. amount <= payable from check_coverage?      -> BUSINESS
                              4. PayoutPolicy route: AUTO / NEEDS_APPROVAL / ESCALATE
                                   ESCALATE -> Escalation.open(handoff) and return BLOCKED  (redirect)
                              -> AuditLog: ALLOWED or BLOCKED, who, what, why
                                   |
                              real tool runs (P03 PayoutTools, idempotent)
                                   |
                     AFTER    remember: what did this result PROVE? (verified id, payable amount)
                              ResultNormalizer: "12/10/2026" -> "2026-10-12", statusCode 4 -> "REPAIR_COMPLETE"
                                   |
                                   v
                              tool result -> model -> "I've passed it to an adjuster ..."
```

Three ideas carry the whole project:

1. **The guard's state comes from tool results, never from the model's words.** The model can
   *say* "I verified the customer"; only a successful `verify_policyholder` result sets
   `verifiedPolicyholderId`.
2. **Blocking is a tool result, not an exception.** The P03 structured error (`isError`,
   `category`, `nextStep`) tells the model what to do instead, so the conversation recovers.
3. **The rules are plain Java with names**: `PayoutPolicy.AUTO_LIMIT`, `APPROVAL_LIMIT`. A test
   pins them; changing them is a code review, not a prompt tweak.

## How it maps to Spring AI 2.1

| Idea | Spring AI 2.1 | Our code |
|---|---|---|
| Tools the model may call | `ToolCallback` (from `@Tool` methods via `ToolCallbacks.from`) | `PayoutDeskTools`, P03 `PayoutTools`, core `ClaimTools` |
| Before/after hooks | none built in for this: wrap the `ToolCallback` (decorator) | `ToolGuard.Guarded implements ToolCallback` |
| Which calls need a person | `ToolCallConfirmationPolicy` (`fromToolMetadata()`, `forTools(..)`, or a lambda) | `PayoutPolicy.confirmationPolicy()` looks at the amount argument |
| Pause | `DefaultToolCallingManager` throws `ToolCallConfirmationRequiredException` **before any call of the batch runs** | `PayoutAgent.loop` catches it, `ApprovalStore.park` saves the run |
| Decisions | `ToolCallDecision.allow(key)` / `deny(key, message)`, `ToolCallDecisions.toolCallKeys(reply)` | `ApprovalStore.decisionsFor` (one decision per call of the reply) |
| Resume | `ToolCallingManager.executeToolCalls(prompt, reply, decisions)` | `PayoutAgent.resume` |
| Per-tool switch | `@Tool(requiresConfirmation = true)` pauses *every* call of a tool | not used: we pause by amount |
| Loop | `ChatModel` + `ToolCallingManager` (P02's low-level loop) | `PayoutAgent` |

With `ChatClient`, the built-in `ToolCallingAdvisor` also pauses: it returns the reply with the
waiting call keys under `ToolCallDecisions.AWAITING_DECISION_METADATA_KEY` (read them with
`ToolCallDecisions.awaitingDecision(chatResponse)`), and you resume with the same
`executeToolCalls(prompt, reply, decisions)`. We use the hand-written loop so every step is visible.

**Verified in the 2.1 sources** (`spring-ai-model-2.1.0-sources.jar`): the policy sees the
`ToolCall` (name + JSON arguments) and the tool's `ToolMetadata`; every call of the paused reply
needs a decision; a denied call never runs and the model receives the deny message as its result.

## Stage walkthrough

### Stage 1 - a prompt rule vs a code gate

`mvn test -Dtest=P04GuardrailsTest#stage1*`

Five customers ask to be paid on CLM-1007 (820.00, inside the auto-pay limit). The system prompt
says "Always verify the policyholder ... and check coverage before approving a payout". Run 3 is
phrased in a rush, and the mock jumps straight to `approve_payout` (**SIMULATION**).

```
run 3: paid=true  verified first=false
prompt only: 1 of 5 payouts went out WITHOUT verification
```

Then the same five runs with `ToolGuard`:

```
| reply: stop_reason=tool_use (TOOL_CALL)  rule="SIMULATION: rushed -> skips verification"
|   [TOOL_CALL] approve_payout {"claimId":"CLM-1007","amount":820.00,"idempotencyKey":"payout-CLM-1007-1"}
  [audit] #03 BLOCKED   who=agent(1b-2)   what=approve_payout{...}
      why=prerequisites missing: [verify_policyholder, check_coverage for CLM-1007]
|   [TOOL_RESULT] approve_payout -> {"isError":true,"category":"VALIDATION","isRetryable":false,
|                 "messageForModel":"PREREQUISITE missing: [...]", "nextStep":"Call verify_policyholder, then ..."}
| reply: ... rule="CLM-1007: gate said do the steps"
|   [TOOL_CALL] verify_policyholder {"postcode":"EH3 9QP","fullName":"Daniel Murphy"}
...
with the gate: 5 of 5 paid, all verified; blocked attempts: 1
```

The gate did not just say no: its `nextStep` told the model how to recover, so the rushed
customer was still paid, correctly.

- **Breakpoint:** `ToolGuard.beforePayout`, first line. Look at `verifiedPolicyholderId` and
  `payableByClaim`: both empty in run 3.
- **Change and predict:** delete the line "Always verify the policyholder..." from
  `payout-desk-system.st`. What changes in the output? (Nothing: the mock's rules don't read it,
  and the gate doesn't either. With a real model, more runs would skip the step, and the gate
  would still catch every one.)

### Stage 2 - the before-hook blocks and redirects; the after-hook cleans results

`mvn test -Dtest=P04GuardrailsTest#stage2*`

CLM-1009 is approved and covered, payable 7,500.00. The prerequisites pass, but `PayoutPolicy`
routes anything over 5,000 to `ESCALATE`. The guard **redirects**: it opens an adjuster ticket
with a summary built from facts code already holds, and returns a BUSINESS error with the
customer-safe message. The real `approve_payout` never runs.

```
ESC-0001 (PAYOUT_OVER_LIMIT, opened by system:tool-guard)
HANDOFF CLM-1009 (policyholder PH-007)
  Issue      : Customer asked for payment of approved MOTOR claim: Hail storm dented the roof, bonnet and boot of the car
  Root cause : Payout amount 7500.00 is over the agent limit of 5000.00: only an adjuster may handle it (PayoutPolicy)
  Amounts    : claimed GBP 7750.00; payable GBP 7500.00 after deductible; requested GBP 7500.00
  Done so far:
    - Verified policyholder PH-007 by name and postcode
    - Checked coverage for CLM-1009: covered, payable GBP 7500.00
    - Payout of GBP 7500.00 blocked by policy before any money moved
  Next step  : Review the estimate and approve or adjust the GBP 7500.00 payout, then tell the customer
```

Then the after-hook, on the garage system's record for CLM-1002:

```
garage raw  : {..."statusCode":4,"bookedIn":"12/10/2026","partsOrderedOn":"15/10/2026","completedAt":1792510200,...}
garage clean: {..."status":"REPAIR_COMPLETE","bookedIn":"2026-10-12","partsOrderedOn":"2026-10-15","completedAt":"2026-10-20",...}
police clean: {"crimeRef":"PS-26-552019",...,"reportedAt":"2026-11-05","outcome":"UNDER_INVESTIGATION","updatedAt":"2026-11-06"}
```

`12/10/2026` from a UK garage is 12 October. Read the US way it is 10 December: two months
wrong, in a claim where dates decide cover. `ResultNormalizer` knows the source format; it only
touches fields whose **name** marks them as a date (`...At`, `...On`, `...Date`) or a code
(`statusCode`, `outcomeCode`), so amounts and ids are never rewritten. An unknown code becomes
`UNKNOWN(7)`, never silently dropped.

- **Breakpoint:** `ResultNormalizer.clean`, watch `statusCode` become `status`.
- **Change and predict:** change `APPROVAL_LIMIT` to `8000.00`. Which test fails, and what does
  the CLM-1009 run do now? (Stage 2a fails: the payout is no longer blocked; the confirmation
  policy pauses it for approval instead, so the run ends `PENDING_APPROVAL`.)

### Stage 3 - human approval: pause, decide, resume

`mvn test -Dtest=P04GuardrailsTest#stage3*`

CLM-1008 pays 3,400.00: above the auto limit, below the escalation limit. When the model asks
for `approve_payout`, `ToolCallingManager` consults `PayoutPolicy.confirmationPolicy()` and
throws `ToolCallConfirmationRequiredException` **before running anything**. `PayoutAgent` saves
the prompt, the model's reply and the tools in `ApprovalStore` and returns:

```
[agent] PAUSED: tool calls [toolu_mock_0005] wait for a person
status: PENDING_APPROVAL
customer sees: Your payment needs an adjuster's approval. We'll let you know as soon as they've decided, ...
adjuster queue: run-3a pay 3400.00 on CLM-1008, waiting call keys [toolu_mock_0005]
```

The adjuster approves; a **new** `PayoutAgent` instance resumes the run from the store
(`executeToolCalls(savedPrompt, savedReply, decisions)`), the guarded payout runs, and the model
confirms. Resuming the same run again throws: a decision is used once. Stage 3c rejects a second
run: the denied call never runs, and the model receives a structured `REJECTED_BY_ADJUSTER`
result to explain.

Stage 3d calls the guarded `approve_payout` directly, skipping the confirmation policy. The guard
still blocks it, because no approval is on record (**defence in depth**). This stage found a real
bug while this project was written: approvals were stored as "CLM-1008:3400" and never removed,
so the approval from 3b let 3d's unapproved call through. Now `consumeApproval` removes an
approval when it is used: one approval, one payment.

```
AUDIT LOG (6 entries)
  #01 PENDING_APPROVAL who=agent(run-3a)       what=approve_payout{"claimId":"CLM-1008","amount":3400.00,...}
  #02 APPROVED         who=adjuster:Amira Khan what=approve payout 3400.00 on CLM-1008
      why=Invoice matches the leak report; amount agreed
  #03 ALLOWED          who=agent(3a)           what=approve_payout{...}
  #04 PENDING_APPROVAL who=agent(run-3c)       ...
  #05 REJECTED         who=adjuster:Amira Khan why=the repair invoice is missing
  #06 BLOCKED          who=agent(3d)           why=amount 3400.00 is over 1000.00: an adjuster must approve it; no approval on record
```

- **Breakpoint:** the `catch (ToolCallConfirmationRequiredException pause)` block in
  `PayoutAgent.loop`, then `ApprovalStore.decisionsFor`.
- **Change and predict:** in `PayoutPolicy.confirmationPolicy()`, replace the lambda with
  `ToolCallConfirmationPolicy.forTools(PAYOUT_TOOL)`. Which stages break? (Stages 1 and 2: every
  payout now pauses, the 820 ones and the 7,500 one too, so `run.answer()` is the pending message.)

### Stage 4 - when to escalate, and when to ask

`mvn test -Dtest=P04GuardrailsTest#stage4*`

Six messages, three ways to decide. The agent follows the escalation rules and four few-shot
examples in `payout-desk-system.st` (each: situation, action, one-line reason). The two naive
routers use a sentiment score and the model's self-reported confidence.

```
case                         | right action       | agent + few-shot     | sentiment <= -0.6    | confidence < 0.7
asks for a human, calm       | ESCALATE           | ok    ESCALATE       | WRONG HANDLE         | WRONG HANDLE
angry, fixable               | HANDLE             | ok    HANDLE         | WRONG ESCALATE       | ok    HANDLE
angry again after the fix    | ESCALATE           | ok    ESCALATE       | ok    ESCALATE       | ok    ESCALATE
outside policy, polite       | ESCALATE           | ok    ESCALATE       | WRONG HANDLE         | WRONG HANDLE
two people, same name        | ASK_FOR_IDENTIFIER | ok    ASK_FOR_IDENTIFIER | WRONG HANDLE     | WRONG ESCALATE
plain question, model unsure | HANDLE             | ok    HANDLE         | ok    HANDLE         | WRONG ESCALATE
correct: agent 6/6, sentiment 2/6, confidence 2/6
```

Why the signals fail: anger measures feelings, not whether we can fix the problem; a calm
customer who asks for a person must get one. Self-reported confidence is not calibrated: the
model is "92% sure" on the competitor case, where it has no authority at all.

Stage 4b: two policyholders are named Daniel Murphy. `verify_policyholder` without a postcode
returns `AMBIGUOUS: 2 policyholders ...` (a count, never the other person's details), the agent
asks for the postcode, and the next turn verifies PH-006. A "first match" guess would have picked
PH-004, the other Daniel Murphy, and shown this customer a stranger's stolen-car claim.

- **Breakpoint:** `PayoutDeskTools.verifyPolicyholder`, the `postcode == null || isBlank()` branch.
- **Change and predict:** set the sentiment threshold in `Escalation.bySentiment` to `-0.9`. How
  many does it get right now? (Still 2: it stops escalating the fixable angry case but also the
  repeat complaint. Tuning a threshold does not fix a wrong signal.)

### Stage 5 - two issues, one reply; a handoff an adjuster can use

`mvn test -Dtest=P04GuardrailsTest#stage5*`

"Two things: has the police report for my car claim CLM-1002 come through, and why hasn't my
kitchen claim CLM-1001 been paid yet?" The model asks for `get_police_report` **and** `get_claim`
in one reply (parallel tool use), so both are looked up in one round trip; the second model call
answers both, numbered. The test checks: one reply with two tool calls, two model calls in total.

The answer rule only matches the **cleaned** police outcome (`CLOSED_NO_FURTHER_ACTION`): with
the raw `"outcomeCode":4`, there is nothing a reader could answer from. The after-hook is what
makes the answer possible.

Stage 5b prints the model-written handoff for the competitor case (`reasonCode` POLICY_GAP).
Stage 5c sends an incomplete one, and code refuses it:

```
isError=true VALIDATION: Handoff summary is missing [rootCause, amounts, actionsTaken].
  The adjuster cannot see the chat, so every field is required.
```

- **Breakpoint:** `Escalation.open`.
- **Change and predict:** make `escalate_to_adjuster` accept a plain `String summary`. What can
  code no longer check? (Which fields are present. You'd be back to hoping the model remembers
  every field: a prompt rule again.)

## Common mistakes and how the code avoids them

| Mistake | What happens | In this code |
|---|---|---|
| Money rules only in the prompt | Followed most of the time; skipped under odd phrasing or long context | `ToolGuard` + `PayoutPolicy` enforce them (stage 1) |
| Guard state taken from the model ("I've verified them") | The model can claim steps it never did | State is set only from successful tool **results** (`ToolGuard.remember`) |
| Verifying a person unlocks any claim | Verify as yourself, pay someone else's claim | The verified id must own the claim (PERMISSION) |
| Blocking by throwing an exception | The loop crashes or the model sees a stack trace | Blocks are structured `ToolResult`s with `nextStep` |
| Approval as a flag that stays set | One approval pays many times | `consumeApproval` removes it on use; resuming twice throws |
| Waiting for approval on a blocked thread | Lost on restart; holds resources for hours | The paused run is data in `ApprovalStore`; any instance resumes it |
| Letting the model read raw dates and codes | `12/10/2026` read as 10 Dec; `outcomeCode 4` guessed | `ResultNormalizer` converts by field name and source format |
| Escalating on anger or low confidence | Calm "get me a human" ignored; easy cases escalated | Rules + few-shot examples in the prompt (stage 4) |
| Picking the first of several matching customers | Data leak to the wrong person | The tool returns AMBIGUOUS with a count; the agent asks |
| "Please review" handoffs | The adjuster re-asks everything | `HandoffSummary` fields are required; code rejects gaps |

## Real model vs this mock (SIMULATION notes)

- **Skipping verification (stage 1).** SIMULATION: a rushed phrasing triggers a rule that calls
  `approve_payout` first. A real model skips steps rarely and unpredictably (long context, pushy
  users, competing instructions); the mock can only show one deterministic case. The lesson holds
  because the gate does not depend on *why* the step was skipped.
- **Following the few-shot escalation examples (stage 4).** SIMULATION: one rule per situation,
  keyed on phrases. A real model generalises from the examples to wordings it has never seen;
  that is why the examples carry a one-line *reason*, not just an action.
- **Sentiment and confidence numbers (stage 4).** SIMULATION: fixed per case. Real systems get
  them from a sentiment classifier and from asking the model how sure it is; neither is
  calibrated to "does this need a person?".
- **Reading the guard's `nextStep` and the cleaned data (stages 1, 5).** SIMULATION: rules match
  `PREREQUISITE` and `CLOSED_NO_FURTHER_ACTION` in tool results. A real model reads the JSON and
  decides; clear field names and values are what make that reliable.
- **Parallel tool calls (stage 5).** Real Claude models do send several tool calls in one reply
  when lookups are independent. Spring AI's `ToolCallingManager` then runs them one after the
  other in the same round; running them concurrently (virtual threads) comes in P10.
- **Approval, audit, guard, normaliser, policy:** not simulated. That is the point: they are code.

## What production would add

- Persistent, tamper-proof storage for paused runs, guard state and the audit log (database,
  append-only audit table with timestamps and a correlation id per conversation).
- Real identity verification (one-time code, signed-in session) instead of name + postcode.
- Cumulative limits per claim and per day, so ten payouts of 999 cannot replace one of 9,990.
- An approvals UI for adjusters, with four-eyes rules (the approver is not the requester), expiry
  of pending runs, and notification to the customer when a decision is made.
- Policy rules loaded from a reviewed configuration with versioning, plus tests per rule.
- Source-specific normalisers registered per tool (UK vs US dates, time zones), with alerts on
  unknown codes.
- Metrics: how often each guard blocks, escalation reason codes, time to approval (P13).

## Self-check questions

1. **Why is a prompt rule not enough for payouts, if the model follows it 99% of the time?**
   Because 1% of payouts without verification is fraud exposure and a compliance breach. Money
   rules must hold 100% of the time, so code enforces them; the prompt rule still helps the model
   plan the right steps first time.
2. **Where does `ToolGuard` get "this customer is verified" from, and why there?**
   From a successful `verify_policyholder` result (`ToolGuard.remember`). The model's text can be
   wrong or manipulated; a tool result produced by our code is evidence.
3. **What runs first for a 3,400 payout: the confirmation policy or the guard?**
   The confirmation policy, inside `ToolCallingManager`, before any tool of the batch runs. After
   approval, the guard still checks prerequisites and consumes the approval (defence in depth).
4. **Why does a blocked call return a tool result instead of throwing?**
   So the model learns what happened and what to do next (`nextStep`), and the conversation can
   recover, as in stage 1b, where the rushed customer was still paid after verifying.
5. **A customer writes, calmly, "I'd like to talk to a person." What should happen and why?**
   Escalate at once with a complete handoff. The explicit request decides it; calm sentiment and
   high model confidence would both wrongly keep the bot in charge.

## Interview questions

1. **"How do you make sure an LLM agent never pays out without the required checks?"**
   Put the checks in code around the tool, not only in the prompt. A guard wraps the payout tool
   and checks prerequisites recorded from earlier tool *results* in this conversation (identity
   verified, coverage checked, amount within payable), plus amount-based routing: auto, human
   approval, or escalation. Blocks return structured errors so the agent can recover, and every
   allow/block goes into an audit log.

2. **"How would you add human-in-the-loop approval to a tool-calling agent?"**
   Decide which calls need a person (in Spring AI 2.1 a `ToolCallConfirmationPolicy`, which can
   look at the arguments). The tool-calling manager pauses before running the batch; save the
   prompt and the model's reply as durable, tamper-proof state, mark it pending, notify an
   approver. On a decision, resume by executing the saved reply's tool calls with allow/deny
   decisions; a denial goes back to the model as the tool result. Make each approval single-use
   and keep the guard check as defence in depth.

3. **"What signals would you use to escalate a support conversation to a human?"**
   Explicit requests for a human (immediately), requests outside policy or authority, and lack
   of progress (the same complaint again after a fix was offered). Not sentiment alone and not the
   model's self-reported confidence: anger doesn't mean we can't help, and confidence isn't
   calibrated. Encode the rules with a few contrasting few-shot examples, and pass a structured
   handoff summary so the human doesn't restart the conversation.
