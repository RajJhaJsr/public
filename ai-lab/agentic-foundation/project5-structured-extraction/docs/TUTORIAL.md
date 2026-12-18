# Project 5 — Structured Extraction: 26-stage tutorial

## Architecture and boundaries

The invoice document is untrusted text. A model proposes typed facts, not a payment or accounting decision. Spring AI maps responses and can validate JSON shape. Java checks cross-field constraints and known source facts. Correctable issues trigger bounded feedback retries; absent or contradictory information routes to review. A separate offline evaluation workflow fits confidence thresholds on labeled calibration examples, evaluates on a held-out split and samples apparently safe predictions. The quality demo is independent of the semantic validator; a production service must combine both gates before automation.

| Layer | Implementation | Output |
|---|---|---|
| Prompt construction | Prompts, ChatClient | System instructions + source |
| Model boundary | StubChatModel | ChatResponse with text or tool calls |
| Output contract | BeanOutputConverter, entity, ToolCallbacks | Java record / schema / arguments |
| Structural validation | Native validateSchema | Valid JSON shape or retry/failure |
| Semantic validation | Validation.check | Typed issues |
| Feedback loop | CorrectionLoop.run | VALID / HUMAN_REVIEW / RETRY_EXHAUSTED |
| Calibration | Quality.fit, thresholds | Segment and confidence-bin empirical accuracy |
| Review | Quality.route, sample | Document-level eligibility or review |
| Monitoring | Quality.weightedError, FeedbackLog | Estimated error and dismissal patterns |

Run `--stage=5.N` for each stage. Printed prompts are safe here because data is synthetic; in production do not log raw financial documents or sensitive tool arguments. Every scripted model is a deterministic teaching double: a changed prompt does not establish model generalization.

## Module 5A — Prompt engineering (4.2)

### 5.1 Zero-shot prompting
Use `ExtractionLab.raw` with a generic system instruction and the invoice in the user message. The model emits prose. Inspect `StubChatModel.prompts()` to see exact message roles. Zero-shot is a baseline, not a guarantee of format. A useful real evaluation compares results on the same unseen dataset.

### 5.2 Few-shot prompting
`Prompts.RULES` plus four examples shows expected treatment of dates, missing vendors, ambiguous packages and conflicting totals. Use a few representative edge cases rather than stuffing the context. The printed examples are field projections; the typed schema is introduced in 5B. Stub returns a normalized metadata object. On real models measure precision/recall and format compliance against a zero-shot baseline.

### 5.3 Ambiguous case examples
Input 'support package' without enough detail. Output category UNCLEAR, not a confident guess. Contrast OTHER (known category outside the list, with detail) with UNCLEAR (insufficient evidence). Do not use confidence alone to resolve ambiguity.

### 5.4 Output consistency and normalization
Two versions of the invoice have different date and supplier formatting. Both scripts return the same ISO date and supplier. Use explicit locale rules; ambiguous numeric dates should be escalated, not silently interpreted. In production use a locale-aware deterministic normalizer and compare actual model responses.

### 5.5 Missing information without fabrication
Missing vendor yields null. `Validation` subsequently routes missing critical facts to review. Avoid mandatory non-null schema fields when real documents can omit them. A missing source field and an extraction failure are different: only the second may be fixable by another extraction.

## Module 5B — Structured output and tool choice (4.3, 2.3)

### 5.6 Java records and conversion
`ExtractionLab.typed(false)` calls `ChatClient.prompt().system(...).user(...).call().entity(Metadata.class)`. Spring AI generates format instructions and converts the response to the record. This avoids ad hoc parsing, but does not establish validity of the underlying facts.

### 5.7 JSON Schema generation
`new BeanOutputConverter<>(Metadata.class).getJsonSchema()` prints the generated schema. Inspect required fields, property types and additional properties. Tool schemas come from `ToolCallbacks.from(new ExtractionTools())`. Inspect both: a text output schema describes the answer, while a tool input schema describes arguments.

### 5.8 Provider-native output versus tool-based extraction
`typed(true)` requests `.entity(Metadata.class, s -> s.useProviderStructuredOutput())`. The stub uses real Anthropic options and asserts that a schema reached the model boundary. No server-side enforcement is tested. The tool path calls the model directly, reads `AssistantMessage.ToolCall.arguments()`, checks the name and executes via `ToolCallingManager`. Extraction tools are pure data sinks. In real systems provider-native output is appropriate for typed answers; tools are appropriate for explicit model-selected operations or schema routing. Neither guarantees factual correctness.

### 5.9 Required, optional and nullable fields
`Metadata` uses `@JsonProperty(required=true)` for mandatory fields and `@Nullable` for supplier. Print the generated schema and inspect required membership and null handling. Optional means omission allowed; nullable means explicit null allowed; provider schema subsets vary. The converter demonstrates explicit null. Never make a genuinely absent fact mandatory merely to satisfy a schema.

### 5.10 Enum and ambiguous categories
`Invoice.Category` contains GOODS, SERVICES, OTHER and UNCLEAR. `otherDetail` must accompany OTHER; UNCLEAR triggers review. Print the full Invoice schema, see its enum. This pattern avoids stuffing unknown cases into the closest category. Add enums versionedly in production.

### 5.11 Tool choice modes
`ExtractionLab.choice` configures actual `AnthropicChatOptions` with the Anthropic SDK union. AUTO may emit text or a tool; ANY requires a tool; FORCED selects extract_metadata; NONE prohibits tool calls. The scripted provider reads and checks the option and emits a known response. The host checks count, selected name and registration before real tool execution, including an intentional mismatch. A provider option alone does not make a stub obey it. Do not leave FORCED on subsequent enrichment turns unless repeated calls are intentional.

### 5.12 Multiple document-specific extraction schemas
`ExtractionTools` exposes metadata and credit-note schemas with distinct descriptions. ANY selects an invoice or credit note in two scripted runs. Inspect both schemas and result history. In production ensure extracted document type matches source and route unknown types to review; avoid generic tools with overlapping descriptions.

## Module 5C — Validation and feedback (4.4)

### 5.13 Schema validation
`schemaRetry()` uses `.entity(RequiredShape.class, s -> s.validateSchema())`. First response has lineCount as a string, second as an integer. Native `StructuredOutputValidationAdvisor` should attach errors and retry; test asserts two calls. This is actual framework wiring, not tested here. A real provider may produce invalid JSON, extra fields or wrong types. Schema validation is separate from business validation; native constraints and response-side retry can be combined. The default retry budget is framework-defined, so set explicit limits for production using the advisor builder.

### 5.14 Semantic validation
`Validation.check` uses BigDecimal arithmetic, ISO date/currency checks, enum rules and independent known source evidence. Example: printed total 50 and two items at 25; model says calculated total 60. JSON is well-formed yet semantically invalid. The validator reports ARITHMETIC. This teaching arithmetic has no tax, discounts or shipping; real invoices need explicit fields and rounding rules.

### 5.15 Retry with specific feedback
`CorrectionLoop.Request` contains original document, failed object, typed errors and attempt number. `ExtractionLab.correction` serializes the failed object and errors into the next prompt and maps the answer with BeanOutputConverter. The stub returns a corrected answer on attempt 2. Avoid repeating the same prompt with no correction signal. Never silently replace the printed total with the computed amount.

### 5.16 Evaluator–optimizer pattern
Generate → deterministic evaluator → feedback → regenerate until valid, non-correctable failure or attempt limit. Success and exhausted-retry examples are provided. The evaluator is deterministic, not a second model; optional model judges can complement it but cannot override hard arithmetic or authorization rules. Conversion exceptions are escalated in this domain loop (the separate stage 5.13 shows structural retries).

### 5.17 Missing information versus correctable error
Run two cases: missing supplier; printed total 60 vs line sum 50. Both stop after one attempt and go to human review. Preserve statedTotal, calculatedTotal and conflictDetected. Evidence is fixture metadata representing a trusted preprocessing result, not a universal OCR or source verification engine. An LLM cannot infer an absent supplier from a blank source. Production source verification must independently check all important fields and line items.

### 5.18 Feedback recording and error pattern analysis
`FeedbackLog.append` writes document ID, detectedPattern and dismissal flag to a temporary TSV. `summarize` groups counts and dismissal rates. Pattern-level analysis can reveal systematic false positives; a dismissal is feedback, not necessarily ground truth. In production persist reviewer identity, reason, time, prompt version and evidence with access controls. This demo deletes its temp file after use.

## Module 5D — Confidence calibration and human review (5.5)

### 5.19 Field-level confidence
A record contains field, value and score, e.g. supplier Acme 0.96. Confidence is self-reported, not a verified probability. Validate finite range and use field-level scores rather than a document-level mean. The typed score example is separate from the offline dataset.

### 5.20 Labeled validation dataset
`Quality.synthetic` creates 600 documents per split (200 each STANDARD, SCANNED, CREDIT_NOTE), each with supplier and total. The synthetic labels and predictions intentionally make some segments weak despite high confidence. Different seeds and IDs separate calibration and evaluation. CSV exports included; regenerate with `DatasetExport`. These synthetic observations are not actual model outputs or empirical evidence of provider performance.

### 5.21 Accuracy per field and document type
`Quality.metric` counts exact equality of prediction and truth. `Quality.metrics` groups by type/field. Compare aggregate versus six segment results; a weak credit-note total segment can be masked by standard invoices. For real datasets normalize values before exact comparison and use independent document-level splits to prevent leakage.

### 5.22 Calibration
`Quality.fit` bins scores into five equal-width bins within each segment, computing empirical correctness with a minimum count of 20. Unknown/sparse bins are not trusted. Evaluate Brier score (mean squared confidence minus binary correctness) and ECE (weighted absolute accuracy–confidence difference) on held-out observations. ECE and Brier are descriptive metrics and finite-sample uncertainty matters. The stage reports calibrated coverage and scores; if coverage differs, compare raw and calibrated metrics on matching subsets. Production can use isotonic regression or Platt scaling with independent fitting and testing.

### 5.23 Threshold selection
`Quality.thresholds` selects the lowest candidate raw score threshold achieving at least 90% empirical correctness and 20 accepted non-ambiguous calibration field observations per segment. Only calibration rows select thresholds. Held-out rows estimate performance, not tune thresholds. A separate empirical-bin score gate is applied in routing. The threshold target is not a guaranteed SLA; use confidence intervals, larger representative data and document-level metrics in production.

### 5.24 Stratified random sampling
`Quality.sample` samples 10% (rounded up) of each auto-eligible document type, without replacement, fixed seed for reproducibility. Reviewers should inspect all required fields on selected documents. Stratifying avoids missing small groups. Production should use fresh unpredictable sampling seeds, log inclusion probabilities and add field/risk strata as needed.

### 5.25 Review routing
`Quality.route` requires supplier and total predictions, no ambiguous source, supported segment thresholds and calibrated scores. Any failed field routes the whole document to HUMAN_REVIEW. An auto-eligible result is not an executed action. Integrate deterministic business validation and an authenticated reviewer workflow before real automation. Unknown categories should fail closed. No actual human UI or queue service is included.

### 5.26 Continuous quality monitoring
`Quality.weightedError` computes a population-weighted error estimate over accepted documents based on sampled correctness. Missing audit coverage returns NaN; example policy pauses automation if estimate exceeds 5% or is unknown. The stage is a single monitoring-window simulation, not a scheduled monitoring service. Track data drift, segment coverage, reviewer turnaround, false-negative rates and model/prompt versions. Recalibrate on new labeled data, then use a fresh test set.

## Production decisions

| Concern | Recommended practice |
|---|---|
| Prompt injection | Separate source data and instructions; independent tool authorization, do not trust delimiters as a security boundary |
| Model selection | Compare on real held-out documents with model/prompt version recorded |
| Financial validation | BigDecimal, ISO codes, source-backed fields, tax/discount handling, independent checks |
| Retries | Bounded, specific errors, distinguish model failure and source absence; timeouts and budget |
| Human review | Review conflicting sources, missing data, low confidence, random high-confidence audit |
| Audit | Durable, access-controlled feedback and lineage; no raw PII in general logs |
| Automation | No payments directly from extraction; require deterministic validation and authorization |

## Official Spring AI references reviewed
- https://docs.spring.io/spring-ai/reference/api/structured-output.html
- https://docs.spring.io/spring-ai/reference/api/structured-output/validation.html
- https://docs.spring.io/spring-ai/reference/api/structured-output/native.html
- https://docs.spring.io/spring-ai/reference/api/chat/anthropic-chat.html
- https://docs.spring.io/spring-ai/reference/api/tools.html
