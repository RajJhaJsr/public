# Docling + Spring AI: from a claim PDF to an answer with sources

Use case: a Kestrel Mutual claims handler has Priya Shah's claim form for CLM-1001 (a PDF with a ruled
table of items) and the HOME-2025-v2 policy wording (a Word file). They ask *"What is the excess for
escape of water?"* and *"What is the total of the items claimed?"* The answers are inside the files, and
the PDF's are inside a **table**. A model can't read a PDF directly, and naive PDF text extraction turns a
table into a jumble of words.

```
docker compose up -d
mvn spring-boot:run "-Dspring-boot.run.profiles=demo"
mvn test -Dtest=DoclingPipelineTest
mvn test -Dtest=DoclingPipelineTest#stage4*
mvn test -Dtest=DoclingContainerTest          (needs the container; skipped without it)
```

## What you'll learn

- **Document parsing comes first in RAG.** Retrieval can only find what parsing produced. Docling reads
  the page layout (headings, reading order, tables) with ML models and gives back clean Markdown.
- How to run a model-backed service **locally in Docker**: a pinned image, a healthcheck, a sync timeout,
  and a client timeout that matches it.
- How to call Docling from Java with the **official Docling client** (`ai.docling:docling-serve-client`).
  There is no Spring AI Docling integration, so a thin adapter (`DoclingClient`) turns it into "file in,
  Markdown out" for the rest of the app.
- **Structure-aware chunking**: one chunk per heading section, heading kept in the chunk, tables kept whole.
- The classic Spring AI RAG chain: `Document` → `EmbeddingModel` → `SimpleVectorStore` →
  `QuestionAnswerAdvisor` → `ChatModel`, and how to get the **sources** back out.
- Testing an HTTP dependency three ways: a fake server on a random port (`FakeDoclingServer`), a mocked bean
  (`@MockitoBean`), and the real container, with the test skipped when the container is down.

## The concept in 2 minutes

```
 INGEST (once per file)
 ┌─────────────────────────┐  POST /v1/convert/source (JSON)    ┌───────────────────────────────────────┐
 │ claim-form-CLM-1001.pdf │ ── file as base64, to_formats=md ─►│ Docling Serve (Docker, :5001)         │
 │ policy-wording….docx    │                                    │  PDF: layout model -> headings, order │
 └─────────────────────────┘ ◄── {"document":{"md_content":…},  │       table model  -> table cells     │
  DoclingClient -> official client  "status":"success", …}     │  DOCX: reads Word styles and tables   │
                   │                                            └───────────────────────────────────────┘
                   ▼ Markdown
   ## 3. Items claimed
   | Item | Supplier | Amount (GBP) |          MarkdownChunker: split at "## ", keep the heading,
   | Total |  | 4,200.00 |                     tables stay whole  ->  Document(id "claim-form-CLM-1001.pdf#2",
                   │                                                         text, metadata {source, section})
                   ▼ VectorStore.add(chunks)      each chunk -> EmbeddingModel.embed -> vector
   SimpleVectorStore (in this JVM)

 ASK (every question)
   "What is the total of the items claimed?"
        │  ChatClient.prompt().user(q).advisors(QuestionAnswerAdvisor).call()
        ▼
   QuestionAnswerAdvisor.before: embed q -> similaritySearch(topK 4, threshold 0.1)
        │  pastes the 4 chunks' TEXT into the user message (template: q + "Context information is below…")
        ▼
   ChatModel.call(prompt) -> "| Total | | 4,200.00 | [section: 3. Items claimed]"
        │
        ▼  ChatResponse metadata "qa_retrieved_documents" = the 4 chunks  ->  sources: ids, files, scores
```

**Why Docling and not "just extract the text".** A PDF has no headings, paragraphs or tables. It has
glyphs at x/y positions and some lines. `SampleDocuments` draws the claim form exactly like that. Plain
text extraction gives you the words in drawing order. Docling runs a layout model, which finds the title,
section headers and text blocks and puts them in reading order. It then runs a table-structure model
(TableFormer), which rebuilds the rows and columns. The result is Markdown, and Markdown carries that
structure in plain text that both chunkers and LLMs understand. For DOCX the structure already exists
(Word styles, real tables), so Docling just maps it. Compare 0.02 s for the DOCX with 4–7 s for the
one-page PDF on CPU.

## How it maps to Spring AI

| Concept | Spring AI 2.1 / Spring | In this project |
|---|---|---|
| Document parser | **none for Docling** (Spring AI has `spring-ai-pdf-document-reader`, `-tika-`, `-markdown-`, `-jsoup-` readers) | the Docling project's `docling-serve-client`, wrapped by `DoclingClient` |
| Docling client | not Spring: `DoclingServeApi.builder().baseUrl().readTimeout().build()`; `convertSource(ConvertDocumentRequest)` with a `FileSource` (filename + base64) and `ConvertDocumentOptions.toFormat(OutputFormat.MARKDOWN)`; the response is a sealed `ConvertDocumentResponse`, `InBodyConvertDocumentResponse` for a normal call | `AppConfig.doclingServeApi`, `DoclingClient.toMarkdown` |
| Chunk | `Document.builder().id().text().metadata()` | `MarkdownChunker` |
| Embedding model (the seam) | `EmbeddingModel` (`call(EmbeddingRequest)`, `embed(Document)`, `dimensions()`) | `mock/HashingEmbeddingModel` |
| Vector store | `SimpleVectorStore.builder(embeddingModel).build()`; `add(docs)` embeds each chunk | `AppConfig.vectorStore` |
| Retrieve + augment | `QuestionAnswerAdvisor.builder(store).searchRequest(SearchRequest.builder().topK(4).similarityThreshold(0.1).build())` | `DocumentQaService` |
| Sources | `chatResponse.getMetadata().get(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS)` (key `qa_retrieved_documents`), each `Document` has `getScore()` | `DocumentQaService.ask` |
| Chat model (the seam) | `ChatModel.call(Prompt)` | `mock/ExtractiveChatModel` |
| Mock or real | `@ConditionalOnProperty` on the mock beans; a provider starter supplies the real beans | `claimdesk.chat-model`, `claimdesk.embedding-model` |

Verified against the jars and the running server (not from memory):
- No `docling` artifact under `org.springframework.ai` or `org.springaicommunity` on Maven Central. The
  Docling project's own Java client is `ai.docling:docling-serve-client` 0.8.2 (with `docling-serve-api`,
  `docling-core`, `docling-bom`, `docling-testcontainers`). Read from its 0.8.2 source jars:
  - Jackson is an optional dependency. `DoclingServeClient.builder()` picks `DoclingServeJackson3Client`
    when `tools.jackson` is on the classpath (Jackson 3 wins if both are present).
  - For an `http` base URL it forces HTTP/1.1. Its comment says FastAPI breaks the JDK client's HTTP/2
    fallback.
  - Defaults: connect timeout 5 s, **read timeout 30 s**, async poll interval 2 s, async timeout 5 min.
  - `convertFiles(Path...)` and `convertSource(request)` both post JSON to `/v1/convert/source`, with
    each file as a `FileSource` (`filename`, `base64_string`). The client never uses the multipart
    `/v1/convert/file`.
  - HTTP status 400 or higher throws `DoclingServeClientException` (status code + body), except 422,
    which throws `ai.docling.serve.api.validation.ValidationException` with the server's messages.
    `status: partial_success` is a 200, so it is **not** an exception: check it yourself.
  - The response model uses Lombok getters: `getDocument().getMarkdownContent()`, `getStatus()` (a
    String), `getErrors()`, `getProcessingTime()`.
- Docling Serve 1.43.0 `/openapi.json`: `POST /v1/convert/source` takes JSON sources (file/http/s3);
  `POST /v1/convert/file` is the multipart twin (`files`, an array of binary). `to_formats`
  is optional (default `md`). The response `ConvertDocumentResponse` requires `document`, `status`, and
  `processing_time`. `document.filename` is required, and `md_content` is filled only when `md` was
  requested. `status` is one of `pending, started, failure, success, partial_success, skipped`. The
  response also has `errors`, `timings`, and a `confidence` block (per-page layout/parse/table/OCR scores
  and a grade such as `"excellent"`). There are also `GET /health`, `GET /ready`, the async variants
  (`/v1/convert/file/async`, then `/v1/status/poll/{task_id}`, then `/v1/result/{task_id}`), and Docling's
  own chunkers (`/v1/chunk/hybrid/file`, `/v1/chunk/hierarchical/file`).
- `QuestionAnswerAdvisor` (spring-ai-vector-store-advisor 2.1.0) joins the chunks with
  `System.lineSeparator()` and pastes **only `Document::getText`**: no metadata, no ids.
- Image: `quay.io/docling-project/docling-serve-cpu:v1.43.0` (published 14 Dec 2026; 6.7 GB on disk).
  The default `docling-serve` image is about twice the size because it includes CUDA libraries.

## Run it

```
docker compose up -d
docker compose ps                         ->  claimdesk-docling   Up 22 seconds (healthy)
curl.exe http://localhost:5001/health     ->  {"status":"ok"}
mvn spring-boot:run "-Dspring-boot.run.profiles=demo"
```

Real output from 17 Dec 2026 (log prefixes trimmed):

```
Ingested claim-form-CLM-1001.pdf: Docling 3.95s, 985 chars of Markdown, 4 chunks

=== INGEST claim-form-CLM-1001.pdf  (Docling 4.0s, 4 chunks)
--- Markdown from Docling ---
## Kestrel Mutual
## Home Insurance Claim Form
## 1. Policyholder details
Name: Priya Shah
...
## 3. Items claimed

| Item                         | Supplier         |   Amount (GBP) |
|------------------------------|------------------|----------------|
| Kitchen flooring replacement | Leeds Floors Ltd |       2,450.00 |
| Kitchen base units           | HomeFit Kitchens |       1,180.00 |
| Emergency plumber call-out   | AquaFix Plumbing |         320.00 |
| Dehumidifier hire (7 days)   | DryRight Hire    |         250.00 |
| Total                        |                  |       4,200.00 |
...
--- chunk ids: [claim-form-CLM-1001.pdf#0, claim-form-CLM-1001.pdf#1, claim-form-CLM-1001.pdf#2, claim-form-CLM-1001.pdf#3]

=== INGEST policy-wording-home-2025-v2.docx  (Docling 0.0s, 4 chunks)
# Kestrel Mutual Home Insurance - Policy Wording HOME-2025-v2
## Section 3: Escape of water
...

=== Q: What is the total of the items claimed?
    A: | Total                        |                  |       4,200.00 | [section: 3. Items claimed]
       source policy-wording-home-2025-v2.docx#3       score 0.33  section "How to make a claim"
       source claim-form-CLM-1001.pdf#2                score 0.27  section "3. Items claimed"
       source policy-wording-home-2025-v2.docx#2       score 0.20  section "Excess"
       source claim-form-CLM-1001.pdf#1                score 0.18  section "2. Claim details"

=== Q: What was the date of loss?
    A: Date of loss: 28 November 2026 [section: 2. Claim details]
       source claim-form-CLM-1001.pdf#1                score 0.55  section "2. Claim details"
       ...

=== Q: What is the excess for escape of water?
    A: | Escape of water             |            500 | [section: Excess]
       source policy-wording-home-2025-v2.docx#2       score 0.51  section "Excess"
       source policy-wording-home-2025-v2.docx#0       score 0.39  section "Section 3: Escape of water"

=== Q: How many days do I have to report a claim?
    A: You must report a claim to us within 30 days of the loss. [section: How to make a claim]

=== Q: Who won the football match yesterday?
    A: I can't answer that from the claim documents.
```

What to notice:
- **Docling rebuilt the table** from lines and positioned text: columns aligned, and amounts right-aligned
  because the cells were right-aligned in the PDF.
- **PDF vs DOCX headings.** The PDF has no heading levels, so every header Docling detected comes out as
  `##`, including the company name. The DOCX has real `Title` and `Heading 1` styles, so it comes out as
  `#` plus `##`.
- `## Kestrel Mutual` and `## Home Insurance Claim Form` are followed directly by another heading, so the
  chunker makes no chunk for them: 6 headings in the PDF, 4 chunks.
- **The first question's top source is the WRONG document.** "How to make a claim" (0.33) beats "Items
  claimed" (0.27): the mock embedding counts words, and "claim" appears in both. The answer is still right,
  because the right chunk was in the top 4 and the model picked the right line. This is why topK is
  greater than 1, and why a real embedding model matters (see "Change and predict" 2).
- The football question retrieves **nothing** (no shared words, so every score is below 0.1). The advisor
  pastes an empty context and the model says it can't answer. The response has no sources.

REST works the same way: `POST /documents` with the PDF answered in 5.5 s with the 4 chunk ids, and
`POST /ask` returned `Date of loss: 28 November 2026 [section: 2. Claim details]` with its sources.

## Breakpoints

| Where | What you see |
|---|---|
| `DoclingClient.toMarkdown`, the line after `docling.convertSource(request)` | `request` (the base64 file) and `response`: `getDocument().getMarkdownContent()` = exactly what Docling made of the file; `getStatus()`, `getProcessingTime()` |
| `DoclingServeClient.execute` (docling-serve-client source) | the real `HttpRequest` (URI, headers, timeout) and the raw JSON response, before Jackson 3 reads it |
| `MarkdownChunker.addSection` | the heading and body of each section as it becomes a `Document` |
| `SimpleVectorStore.add` (Spring AI source) | each chunk going through `embeddingModel.embed(document)` |
| `QuestionAnswerAdvisor.before` (Spring AI source) | `documents` (the retrieved chunks, with scores) and `augmentedUserText` (the prompt the model really gets) |
| `ExtractiveChatModel.answer` | the question and context parsed back out of that prompt, and each line's score |
| `DocumentQaService.ask`, at `retrieved` | the same chunks, read back from response metadata, which become the sources |

Run `DoclingPipelineTest#stage4*` in the debugger. It needs no Docker, because it replays a real Docling
response from `src/test/resources/docling/convert-claim-form.json`.

## Change and predict

Predict first, then run.

1. **Ask for a table row without the header.** In `ExtractiveChatModel`, stop adding `tableHeader` to
   the row text. *Predict:* stage 4 answers with the header row `| Item | Supplier | Amount (GBP) |`
   instead of the Total. The header and the Total row tie, and the first line wins. A table row only means
   something with its column headers. Keep that in mind when you chunk big tables: repeat the header in
   every chunk.
2. **topK 1.** In `DocumentQaService`, set `topK(1)` and run the demo. *Predict:* "total of the items
   claimed" now retrieves only "How to make a claim" (score 0.33). The answer becomes a line about
   claims, or "can't answer". Retrieval quality, not the model, decides what can be answered.
3. **Chunk by fixed size instead of headings.** Replace `MarkdownChunker` with Spring AI's
   `TokenTextSplitter` (in `spring-ai-commons`). *Predict:* some chunks start mid-table or mid-sentence
   and lose their heading, so the `[section: …]` in answers becomes useless.
4. **Make the PDF a scan.** Render the PDF page to an image and convert that instead. *Predict:* Docling
   still works, because OCR is on by default (`do_ocr`), but it is slower and the confidence block has an
   `ocr_score`. Look at `confidence.mean_grade` in the raw response (`curl.exe -F files=@… http://localhost:5001/v1/convert/file`).
5. **Stop the container and run `mvn test`.** *Predict:* 6 tests pass and `DoclingContainerTest` reports
   2 skipped, not failed. (Verified: `Tests run: 2, Failures: 0, Errors: 0, Skipped: 2`.)
6. **Ask for `to_formats=json`.** *Predict:* `md_content` is `null` and `json_content` holds the
   DoclingDocument (every element with its page, bounding box and provenance). `DoclingClient` throws
   "returned no Markdown". That JSON is what you'd use for page-level citations.

## Common mistakes and how the code avoids them

| Mistake | What happens | Here |
|---|---|---|
| Keeping the client's default read timeout (30 s) | Big PDFs take minutes on CPU, and the client gives up while Docling keeps working | `.readTimeout(docling.read-timeout = 300s)`, matching `DOCLING_SERVE_MAX_SYNC_WAIT: "300"` in compose |
| Assuming the client throws on a bad conversion | `partial_success` and `failure` come back as HTTP 200, so no exception | `DoclingClient` checks `getStatus()` itself |
| Faking the official client with `MockRestServiceServer` | Nothing is intercepted: it uses the JDK `HttpClient`, not `RestClient` | `FakeDoclingServer` fakes the server instead |
| Treating `partial_success` as success | Pages silently missing from the index; answers say "not in the policy" | `DoclingClient` throws unless `status == success` (stage 3) |
| Sending a file with no file name | Docling detects the format from the extension; `ByteArrayResource.getFilename()` is `null` | `DoclingClient` refuses it; `MultipartFile.getResource()` / `FileSystemResource` keep the name; the tests override `getFilename()` |
| `latest` image tag | The API changes under you on the next pull | pinned `docling-serve-cpu:v1.43.0` |
| Starting the app before Docling is ready | The first conversions fail while models load (about 20 s) | compose `healthcheck` on `/health`; `DemoRunner` checks `isHealthy()` first |
| Chunks without their heading | "250" with no idea it is the excess | every chunk starts with `## <heading>` and has `section` metadata |
| Expecting the advisor to show the model chunk ids | It pastes text only, so the model can't cite ids | sources come from `RETRIEVED_DOCUMENTS` metadata; the heading inside the text lets the model name the section |
| Parsing prompts with `\n` on Windows | The advisor's rendered template had `\r\n` line endings on this machine, and the mock found no context (seen in the first test run) | `ExtractiveChatModel` normalises `\r\n` first |
| A test that needs Docker failing the build | CI or a laptop without Docker goes red | `assumeTrue(health)` in `@BeforeAll`: skipped, not failed |

## Real model vs this mock (SIMULATION notes)

- `HashingEmbeddingModel` is a bag of words hashed into 256 dimensions. It finds chunks that share the
  question's words ("claim" pulled in the wrong document above). It can't match "burst pipe" to "escape
  of water". A real embedding model can, so the ranking problem above mostly goes away.
- `ExtractiveChatModel` quotes **one** line. A real model reads all 4 chunks, can combine facts
  ("excess 500, claimed 4,200, so the payable amount before limits is 3,700"), and follows the system
  prompt ("quote amounts exactly, name the section"). It can also ignore that system prompt or make
  things up, which is why production needs grounding checks (P06's `CoverageAnswer.check` idea).
- Docling is **not** simulated: it is the real service, and its models are real.

## What production would add

- **A persistent vector store** (PgVector, Elasticsearch, Redis …) instead of `SimpleVectorStore`, which
  is in memory and lost on restart. Also delete-and-replace on re-ingest, keyed by file hash.
- **Async conversion** (the client's `convertSourceAsync`, which submits a task and polls it, or a queue) for large or batch uploads, and
  Docling scaled out (`DOCLING_SERVE_ENG_KIND=rq` with workers, or several containers behind a load
  balancer). Use a GPU image (`docling-serve-cu13`) if volume justifies it.
- **Security**: `DOCLING_SERVE_API_KEY` (clients send `X-Api-Key`), no public port, max file size and
  page limits (`DOCLING_SERVE_MAX_FILE_SIZE`, `DOCLING_SERVE_MAX_NUM_PAGES`), and malware scanning of
  uploads. Claim documents contain PII: follow P12's redaction and access rules.
- **Pre-downloaded models** (`DOCLING_SERVE_ARTIFACTS_PATH` on a volume) so containers start offline and fast.
- **Quality gates** from Docling's `confidence` block: route `poor` pages to a human, and keep page
  numbers and bounding boxes (from `json_content`) for citations a handler can click.
- **Better chunking**: repeat table headers in split tables, add document-level metadata (claim id,
  policy version) for filtering, or use Docling's own `HybridChunker` (`/v1/chunk/hybrid/file`).
- **Evaluation** (P09): a golden set of questions per document type, run on every parser or chunker change.

## Self-check questions

1. Why does the PDF take seconds and the DOCX milliseconds?
2. Where do the sources in the answer come from, given that the advisor never shows the model a chunk id?
3. The best-scoring source for "total of the items claimed" was the wrong document. Why was the answer still right, and what single setting would have broken it?
4. What does Docling return if 1 page of a 30-page PDF fails, and what does this app do with it?
5. Which two settings must agree so a slow conversion doesn't fail on one side and keep running on the other?
6. How would you switch to a real chat model without touching `DocumentQaService`?
