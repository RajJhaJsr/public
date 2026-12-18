# P07 - Structured output and document extraction

Use case: repair invoices, police reports and claim forms arrive in every layout imaginable: a dotted
list (FlowFix), a pipe table (Northgate), a letter with the amounts inside sentences (Hartley), a
handwritten job sheet with no prices (Bob's Roofing). Code needs **records**, not prose.

```
mvn test -Dtest=P07*
mvn test -Dtest=P07ExtractionTest#stage5*
```

## What you'll learn

- Two ways to get JSON out of a model: ask for JSON text and parse it (`.entity()`), or make the model call an extraction tool whose input schema is your record, and read the arguments.
- tool_choice: `auto` (the model may answer in text), `any` (it must call one of the tools), or a named tool (it must call that one), and when to use each.
- Schema design: optional fields for things a document may not contain, OTHER + detail, UNCLEAR, and format rules.
- Few-shot examples make the output consistent across layouts.
- A schema guarantees syntax, not meaning. Code validates meaning, retries with the exact errors, and stops when the data simply is not in the document.

## The concept in 2 minutes

```
                    Option A: .entity(Invoice.class)
 document ──► user msg + "Your response should be in JSON format ... <schema>" ──► model ──► TEXT
                                                                         BeanOutputConverter.convert(text)
                                                     "Here is the extracted invoice: {..." ──► parse error

                    Option B: an extraction tool + tool_choice
 document ──► user msg, tools=[extract_invoice(schema = Invoice record)], tool_choice=tool(extract_invoice)
                ──► model ──► tool_use: extract_invoice {"supplier":..., "lineItems":[...], ...}
                                         └─ the ARGUMENTS are the result: Jackson -> Invoice record
                                            (the tool is never executed)

 Invoice ──► ExtractionValidator ──► no issues ──► low-confidence fields? ──► NEEDS_REVIEW / ACCEPTED
                 │ FIXABLE issues (sums, wrong field, format)
                 ▼
             retry: document + previous extraction + exact errors ──► model ──► validate again (max 3,
                 │ stop if no progress)
                 │ only MISSING issues (not in the document)
                 ▼
             MISSING_DATA: stop at once, ask for a better document
```

Why Option B is more reliable: with a tool, the provider makes the model produce arguments that fit the
input schema, so there are no stray sentences, markdown fences or half-written objects. A schema
still says nothing about whether the numbers are **right**: the line items may not add up, an hourly
rate may land in the amount field, or a "required" field may be filled with an invented value.

## tool_choice

| Value | Anthropic API | Model behaviour | Use it for |
|---|---|---|---|
| `auto` (default) | `{"type":"auto"}` | may call a tool or answer in text | agents, where answering directly is fine |
| `any` | `{"type":"any"}` | must call one of the offered tools; picks which | several schemas, document type unknown |
| tool | `{"type":"tool","name":"extract_document_metadata"}` | must call exactly that tool | a guaranteed step, e.g. metadata before enrichment |
| `none` | `{"type":"none"}` | must not call tools | a final text-only answer while tools stay defined |

With `any` or a named tool the API makes the reply a tool call directly, with no text before it, and the
stop reason is `tool_use`. **Spring AI 2.1 has no portable tool-choice option** (only provider options,
such as `AnthropicChatOptions.toolChoice`), so `core/ToolChoice` is a small stand-in: it travels in
the Prompt's options and `MockChatModel` enforces it (stage 2d shows a script that breaks the rule failing).

## How it maps to Spring AI

| Concept | Spring AI 2.1 | Here |
|---|---|---|
| JSON as text | `ChatClient...call().entity(Type.class)` -> `BeanOutputConverter` (`getFormat()` appended to the user message by `ChatModelCallAdvisor`, `convert(text)` with Jackson) | `ExtractionService.asEntity` |
| Native structured output | `StructuredOutputChatOptions.outputSchema` + `AdvisorParams.ENABLE_NATIVE_STRUCTURED_OUTPUT` (or `useProviderStructuredOutput()`): the provider constrains the reply to the schema | mentioned only: the mock has no such mode |
| Schema from a record | `JsonSchemaGenerator.generateForType`, used by `FunctionToolCallback.builder(name, fn).inputType(Type)`; all properties required unless `@ToolParam(required = false)` | `ExtractionService.tool`, `Extractions` |
| Field descriptions | `@ToolParam(description = ...)` on record components (it targets FIELD) | `Extractions.Invoice` |
| Tool definitions without execution | plain `ChatModel.call(new Prompt(messages, options))`: no ChatClient, so no tool loop | `ExtractionService.call` |
| tool_choice | not portable in 2.1 | `core/ToolChoice` |
| Validation, retry | none built in: plain Java | `ExtractionValidator`, `RetryingExtractor` |

Core changes (backward compatible): `core/ToolChoice` (new) and 6 lines in `MockChatModel.buildResponse`
that enforce it. New fixtures: `extraction-documents.json` (EX-7001 letter, EX-7002 job sheet, EX-7003 tree
surgeon, EX-7004 ambiguous police log); prompts `extraction-system.st` + `extraction-examples.txt`.

## Stage walkthrough

### Stage 1 - `.entity()` first, then a tool schema
Expected: 1a prints the Northgate invoice parsed from JSON text, and the format line that `.entity()` added
to the user message. 1b: `parse failed: StreamReadException: Unrecognized token 'Here'`. 1c prints the
start of the generated input schema, then `stop_reason=tool_use tool=extract_invoice` and a clean
Invoice from the same letter.
Breakpoint: `BeanOutputConverter.convert` (Spring AI), then `ExtractionService.call`.
Change and predict: make the chatty rule wrap the JSON in a ```json fence instead of a sentence. Does
1b still fail? (No: the converter's default cleaners strip whitespace, `<thinking>` tags and markdown
fences. A sentence before the JSON is what breaks it.)

### Stage 2 - tool_choice auto vs any vs forced
Expected: auto -> `tool call? false | stop_reason=end_turn` with a prose description; any ->
`extract_police_report` with `fault=THIRD_PARTY`; forced -> `extract_document_metadata`
with `documentType=POLICE_REPORT`; 2d prints the mock's refusal of a text answer under `any`.
Breakpoint: `ToolChoice.enforce`.
Change and predict: in 2b, offer only the invoice tool. What would a real model do? (It must still call a
tool, so it fills an invoice from a police report: `any` guarantees *a* call, not a sensible one. Offer
every schema that can occur. The mock does not check which tools were offered, so here the rule still
returns a police report: one more reason to validate results in code.)

### Stage 3 - schema design
Expected: `Invoice required: [category, conflictDetected, currency, lineItems, supplier]` vs NaiveInvoice
requiring everything; the naive extraction of Bob's job sheet invents `INV-0001`, today's date and zero
prices, while the good schema returns nulls; `OTHER / tree surgery`; `UNCLEAR / The two drivers'
accounts conflict...`; the letter's date and pound amount become `2026-12-03`, `GBP`, `630.00`.
Breakpoint: inspect `tool.getToolDefinition().inputSchema()`.
Change and predict: remove `required = false` from `statedTotal`. Which stage-5 outcome changes, and why
is that dangerous? (A model under pressure fills it, e.g. 0.00; the "missing" signal disappears and
a wrong value slips into the claim.)

### Stage 4 - few-shot examples
Expected: a three-row table. Without examples the dotted list gets `VAT=line item` and the letter gets
`OTHER, no=null`; with the three examples every row has VAT in `vat`, a proper category and an
invoice number.
Breakpoint: `ExtractionService` constructor: look at the rendered system prompt.
Change and predict: delete EXAMPLE 2 (the letter) from `extraction-examples.txt`. In this mock nothing
changes (the rule only checks for "EXAMPLE 1"); with a real model, which row would you expect to drift back?

### Stage 5 - validate, retry, stop
Expected: 5a `attempt 1: [FIXABLE lineItems: line items 1530.00 + VAT 0 = 1530.00, but the printed total is
2150.00 ...]`, the retry message (previous extraction + exact errors), `attempt 2: valid`, `ACCEPTED after
2 attempts`. 5b: three MISSING issues, `MISSING_DATA` after one call. 5c: `NEEDS_REVIEW low confidence:
[invoiceNumber=0.6]`.
Breakpoint: `RetryingExtractor.extract`, on the `service.retry(...)` line.
Change and predict: make the retry rule return `NORTHGATE_RATE_AS_AMOUNT` again. (Attempt 2 shows the same
issue, so the extractor stops with GAVE_UP after 2 attempts, not 3: no progress, no point continuing.)

## Common mistakes and how the code avoids them

| Mistake | Here |
|---|---|
| Parsing free text and hoping | Option B: forced tool call, arguments parsed into a record |
| `tool_choice=auto` for a pipeline step | forced tool for the step that must happen; `any` when the type is unknown |
| Every field required | `@ToolParam(required = false)` + "null if not printed" |
| Closed enums with no escape | OTHER + `categoryDetail`, UNCLEAR + `faultDetail` |
| Trusting the model's own arithmetic | the validator recomputes; `calculatedTotal`/`conflictDetected` are hints |
| "Please try again" retries | the retry carries the document, the previous JSON and the exact errors |
| Retrying for data that isn't there | MISSING issues stop at once; identical issues twice stop too |
| Auto-accepting everything that validates | field confidence below 0.7 -> NEEDS_REVIEW |
| Format left to chance | ISO dates, decimal amounts, ISO 4217 codes stated in the prompt and the field descriptions |

## Real model vs this mock (SIMULATION notes)

- **Chatty JSON (1b).** Real models asked for "JSON only" sometimes add a sentence or a fence, especially
  after long prompts. The mock always does it for one document so the failure is visible.
- **auto answers in prose (2a).** A real model under `auto` usually calls an obviously relevant tool, but not
  always. The mock never does for that document, to show what `auto` permits.
- **Required fields invite invention (3b).** Real models fill required fields with plausible values rather
  than break the schema. The mock's invented `INV-0001` is the illustration.
- **Few-shot consistency (4).** Real models generalise from examples in subtle ways; the mock switches
  behaviour on the presence of "EXAMPLE 1". It can only show the *effect*, not the mechanism.
- **Value in the wrong field (5a).** Misreading a rate as an amount is a typical real error on tables;
  the mock does it on the first try in the sloppy script and fixes it when shown the exact error.
- **Confidence (5c).** Real models' self-reported confidence is poorly calibrated (P9 measures it). Use it
  for routing only after checking it against labelled data.

## What production would add

- Native structured output where the provider supports it, plus Option B as a fallback.
- PDF/image input (OCR or a vision model), page references per field, and bounding boxes for reviewers.
- One schema version per document type, with the prompt version, stored next to every extraction.
- More semantic checks: VAT rate, dates against the claim's loss date, supplier against known garages.
- A review UI for MISSING_DATA and NEEDS_REVIEW, whose corrections feed back as new few-shot examples and test cases.
- Batch extraction for documents nobody waits for (P13) and measured accuracy per document type (P9).

## Self-check questions

1. **Why does a tool schema produce valid JSON more reliably than "reply in JSON"?** The provider forces the tool arguments to follow the input schema; free text has no such guarantee and can carry prose or fences around the JSON.
2. **When do you use `any` instead of forcing one tool?** When several schemas exist and you don't know the document type: the model must extract and picks the schema that fits.
3. **Why is `invoiceNumber` optional in the schema?** Some documents have none; a required field pushes the model to invent one, which is worse than a null you can route to a person.
4. **The validator finds that the line items don't add up. What goes into the retry?** The document, the previous extraction and the exact error ("line items 1530.00 + VAT 0 = 1530.00, but the printed total is 2150.00"), so the model can find and fix the field.
5. **Why does the extractor not retry when the total is missing?** The total is not in the document. A retry cannot find it; it can only make the model guess. Stop and ask for a proper invoice.

## Interview questions

1. **"How would you build reliable data extraction from varied documents with an LLM?"** Define the target as a typed schema with optional fields, OTHER/UNCLEAR escapes and format rules; extract via a forced tool call or native structured output; add 2-4 few-shot examples of tricky layouts; validate meaning in code; retry with exact errors; route missing data and low-confidence fields to people; measure accuracy per document type.
2. **"What does tool_choice do and when would you force a tool?"** It controls whether the model may answer in text (auto), must call some tool (any) or a specific one. Force a tool when a step must always happen, such as extracting metadata before enrichment, or for extraction where text output is useless.
3. **"Your extraction passes schema validation but is wrong. Why, and what do you do?"** A schema checks shape, not truth: values can be in the wrong field, sums can disagree, values can be invented to fill required fields. Add semantic checks (totals, dates, cross-field rules), have the model report its own sum and a conflict flag, retry with the specific errors, and keep a human review path.
