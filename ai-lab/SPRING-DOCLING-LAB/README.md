# claimdesk-docling

Docling (IBM's document converter, running in Docker) turns claim PDFs and Word files into Markdown. Spring AI
then chunks the Markdown, embeds it into an in-memory vector store, and answers questions with sources.

```
 samples/*.pdf, *.docx ──► Docling Serve (Docker, :5001) ──► Markdown ──► MarkdownChunker ──► SimpleVectorStore
                                                                                                 │
 "What is the excess for escape of water?" ──► ChatClient + QuestionAnswerAdvisor ◄──── top 4 chunks
                                                     │
                                                     ▼
                         "| Escape of water | 500 | [section: Excess]"  + sources (chunk ids, scores)
```

Stack: Java 21, Spring Boot 4.2.0, Spring AI 2.1.0, Docling Serve v1.43.0 (CPU image).
The chat model and embedding model are **mocks by default**, so you need no API key: only Docker.

Full walkthrough (concepts, breakpoints, change-and-predict, mistakes): [docs/docling-rag.md](docs/docling-rag.md).

## 1. Start Docling

```powershell
docker compose up -d
```

The first pull is about 4 GB compressed (6.7 GB on disk). Then check that it is healthy:

```powershell
docker compose ps
```

```powershell
curl.exe http://localhost:5001/health
```

`docker compose ps` shows `(healthy)` and `/health` returns `{"status":"ok"}`. It needs about 20 seconds
after start to load its layout and table models. `http://localhost:5001/docs` is the API (Swagger UI) and
`http://localhost:5001/ui` is Docling's own demo page. Stop it with `docker compose down`.

## 2. Run the end-to-end demo

```powershell
mvn spring-boot:run "-Dspring-boot.run.profiles=demo"
```

It ingests everything in `samples/`, prints the Markdown that Docling returned and the chunk ids, then
asks five questions and prints each answer with its sources. It needs no web server and exits when done.

## 3. Or use the REST API

```powershell
mvn spring-boot:run
```

```powershell
curl.exe -F "file=@samples/claim-form-CLM-1001.pdf" http://localhost:8080/documents
```

```powershell
curl.exe -H "Content-Type: application/json" -d '{"question":"What was the date of loss?"}' http://localhost:8080/ask
```

That quoting is for PowerShell 7.3 or later. In Git Bash, use the same command with `curl`.
`GET /docling/health` returns `{"doclingUp":true}`. Uploads up to 20 MB are accepted.

## 4. Tests

```powershell
mvn test
```

| Test class | Needs Docker? | What it covers |
|---|---|---|
| `DoclingPipelineTest` (stage1..5) | no | chunker; what the official Docling client sends (to `FakeDoclingServer`, a JDK `HttpServer` on a random port that replays a **real** captured response); `partial_success` is rejected; ingest then ask, with sources; the "can't answer" path |
| `DocumentControllerTest` | no | the real Spring context and REST endpoints, with `DoclingClient` replaced by `@MockitoBean` |
| `DoclingContainerTest` | **yes** | the real container converts the sample PDF and DOCX, then answers questions. **Skipped** (not failed) when nothing answers on `localhost:5001/health` |

## Switch to a real model

The two model beans in `AppConfig` are the only seams. Example with OpenAI (chat and embeddings):

1. In `pom.xml`, uncomment `spring-ai-starter-model-openai`.
2. In `application.yml`, set `claimdesk.chat-model: provider` and `claimdesk.embedding-model: provider`, plus:
   ```yaml
   spring.ai.model.chat: openai
   spring.ai.model.embedding: openai
   spring.ai.openai.api-key: ${OPENAI_API_KEY}
   ```
Anthropic (`spring-ai-starter-model-anthropic`, `spring.ai.anthropic.api-key`) has no embedding model:
keep `claimdesk.embedding-model: mock`, or pair it with another provider's embeddings.
Property names were checked in the 2.1.0 auto-configuration jars. The project was **not** run against a
real provider, because there is no key here.

## The Docling client

Neither Spring AI 2.1.0 nor Spring AI Community has a Docling integration (checked on Maven Central,
17 Dec 2026). This project uses the Docling project's own Java client, `ai.docling:docling-serve-client`
0.8.2 (MIT, from [docling-java](https://docling-project.github.io/docling-java)):

- It brings no Jackson of its own. It finds Jackson 3 (`tools.jackson` 3.1.8, from Spring Boot 4) on the
  classpath and uses its Jackson 3 implementation. Only Jackson 3 is on this classpath (checked with
  `mvn dependency:tree`).
- It sends the file **base64-encoded inside JSON** to `POST /v1/convert/source`, not as a multipart
  upload to `/v1/convert/file`. The Docling container's log shows `"POST /v1/convert/source HTTP/1.1" 200`.
- Its default read timeout is **30 s**. `AppConfig` sets it from `docling.read-timeout` (300 s).
- It uses the JDK `HttpClient` (forced to HTTP/1.1 for `http://` URLs), not Spring's `RestClient`. So the
  unit test fakes the **server** (`FakeDoclingServer`) rather than the client.

`DoclingClient` is this app's thin adapter around it: Spring `Resource` in, Markdown out, and anything
other than `status: success` rejected. The fields were checked against the running server's
`/openapi.json` (Docling Serve 1.43.0) and the client's 0.8.2 source jars.

## Layout

```
docker-compose.yml               Docling Serve, pinned image, healthcheck
samples/                         claim-form-CLM-1001.pdf (form with a ruled table), policy-wording-home-2025-v2.docx
src/main/java/com/learn/docling/
  DoclingClient                  adapter over the official client: Resource -> Markdown (POST /v1/convert/source)
  MarkdownChunker                one chunk per heading section
  DocumentQaService              ingest(file) and ask(question)
  DocumentController             REST: /documents, /ask, /docling/health
  DemoRunner                     the "demo" profile: ingest samples/, ask, print
  AppConfig                      all beans; the mock-or-provider switch
  mock/HashingEmbeddingModel     bag-of-words embeddings (no API key)
  mock/ExtractiveChatModel       answers by quoting the best context line (no API key)
src/test/java/.../FakeDoclingServer  a fake Docling Serve (JDK HttpServer) for the unit tests
src/test/java/.../SampleDocuments   regenerates samples/ (PDFBox for the PDF, hand-zipped XML for the DOCX)
```
