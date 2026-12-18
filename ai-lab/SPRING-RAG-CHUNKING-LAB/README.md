# Spring RAG Chunking Lab

A small, inspectable Spring application for learning **structural chunking** and **parent-child retrieval**. The use case is a knowledge assistant explaining fictional wholesale-payment procedures.

Start without a model. Inspect source documents, child chunks, parent links, and selected context. Then enable real Spring AI embeddings and generation with local Ollama.

**Structural chunking chooses boundaries. Parent-child retrieval chooses how much related context to return.**

![Learning architecture](docs/architecture.png)

## What is included

| Item | Purpose |
|---|---|
| One Maven/Spring Boot project | Easy to import and debug in IntelliJ |
| Three readable Markdown manuals | Wire review, ACH operations, anomaly feature definitions |
| Structural parser/chunker | Preserves heading paths, paragraphs, lists, tables, notes, and fenced code |
| Two retrieval modes | Compare child-only evidence with expanded parent sections |
| Optional Ollama profile | Actual Spring AI embeddings, cosine search, and `ChatClient` generation |
| Inspectable JSON APIs | See every matched child, selected source, omitted unit, and retrieval action |
| Six test classes | Parsing, retrieval, golden tasks, HTTP, generation wiring, provider contracts |
| Nine-lesson guide | Exercises, code reading order, debugger breakpoints, evaluation concepts |

The documentation is synthetic teaching material, not BNY policy. The application cannot authorize or release payments.

## Run without a model first

Requirements: a **JDK 17 or newer** (JDK 21 is suitable), plus internet access for initial Maven downloads. No separate Maven installation, Docker, database, Python, or API key is needed.

Extract the ZIP. Open the inner `spring-rag-chunking-lab` folder and import `pom.xml` in IntelliJ. Set the project JDK, then run:

**Windows PowerShell:**

```powershell
.\mvnw.cmd clean verify
.\mvnw.cmd spring-boot:run
```

**macOS / Linux:**

```bash
chmod +x mvnw
./mvnw clean verify
./mvnw spring-boot:run
```

Open <http://localhost:8080/api/status>. The service binds to `127.0.0.1`. It exposes JSON APIs rather than a chat webpage.

| Mode | Search | Generation |
|---|---|---|
| Default | `KEYWORD_OVERLAP_DEMO`: deterministic word matching | Disabled; `/api/ask` returns 503 with instructions |
| `ollama` profile | Real model embeddings and cosine similarity in `SimpleVectorStore` | Real local model called through Spring AI `ChatClient` |

The keyword demo is **not semantic search, BM25, an LLM, or fake embeddings**. It keeps the first experiment predictable. Both modes use the same parsing and parent-expansion code.

## Your first experiment

In a second PowerShell terminal, from the project folder:

```powershell
$request = Get-Content -Raw .\examples\compare-request.json
$result = Invoke-RestMethod -Uri http://localhost:8080/api/compare `
  -Method Post -ContentType 'application/json' -Body $request
$result.structural.context
$result.parentChild.context
```

Or with curl on macOS/Linux:

```bash
curl -s http://localhost:8080/api/compare \
  -H 'Content-Type: application/json' \
  --data-binary @examples/compare-request.json
```

The question is `client callback verification`, with `topK: 1`.

| Output | What to observe |
|---|---|
| `structural.childHits` | The matched callback subsection |
| `structural.context` | Callback procedure and its source label |
| `parentChild.childHits` | Exactly the same child hits; comparison searches once |
| `parentChild.context` | Also includes approval requirements and the negative-list override |
| `evidence` | Selected source units, heading paths, content versions, and locations |
| `trace` | Retrieval actions, not hidden model reasoning |

Parent retrieval improves evidence coverage in this example. A careful model with child-only evidence should acknowledge missing requirements; it is not inevitable that child-only retrieval produces a wrong answer.

Open `examples/comparison-response.json` for captured application output. Continue with [the nine-lesson guide](docs/LEARNING-GUIDE.md).

## Enable real local RAG

Install Ollama from <https://ollama.com/download> and ensure its local service is running:

```text
ollama pull nomic-embed-text
ollama pull llama3.2:3b
ollama list
```

Stop the demo application with Ctrl+C. Restart with the Ollama profile:

```powershell
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=ollama"
```

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=ollama
```

Startup embeds the children. The parents stay as ordinary source text in memory. The index rebuilds on every restart. `/api/status` should show `OLLAMA_EMBEDDING_COSINE` and `generationEnabled: true`.

```powershell
$request = Get-Content -Raw .\examples\ask-request.json
$answer = Invoke-RestMethod -Uri http://localhost:8080/api/ask `
  -Method Post -ContentType 'application/json' -Body $request
$answer.answer
$answer.retrieval.context
$answer.warnings
```

```bash
curl -s http://localhost:8080/api/ask \
  -H 'Content-Type: application/json' \
  --data-binary @examples/ask-request.json
```

Expected supported points: callback verification alone is insufficient; purpose/evidence review and two reviewers are required; a confirmed negative-list match requires escalation. Inspect the actual selected evidence before assessing the answer. Rankings and wording depend on the model; temperature zero does not guarantee perfect or identical results.

Nomic requires `search_document: ` for documents and `search_query: ` for queries. These are configured in `application-ollama.yml`. When changing `OLLAMA_EMBED_MODEL`, update its task instructions too and rebuild the index.

## API reference

| Endpoint | Purpose |
|---|---|
| `GET /api/status` | Search backend, generation availability, corpus counts |
| `GET /api/documents` | Original documents and versions |
| `GET /api/children?documentId=wire-review` | Inspect structural chunks and parent links |
| `GET /api/parents?documentId=wire-review` | Inspect larger source sections |
| `POST /api/retrieve` | Retrieve with `STRUCTURAL` or `PARENT_CHILD` mode |
| `POST /api/compare` | Same search, two contexts, no generation |
| `POST /api/ask` | Retrieve then generate; requires the Ollama profile |

`query` must be nonblank and at most 1200 characters. `topK` is 1–10 and counts child hits, not parents. It defaults to 1 for comparison and 3 for retrieve/ask. Default retrieval mode is `PARENT_CHILD`. Invalid requests return 400. `requests.http` includes ten experiments for IntelliJ's HTTP client where available.

## Read the code in this order

All classes are under `src/main/java/com/example/raglab`.

| Order | Class | Concept |
|---|---|---|
| 1 | `Knowledge` | Source, parent, child, hit, evidence, answer records |
| 2 | `MarkdownChunker` | CommonMark syntax tree, block packing, table splitting |
| 3 | `Catalog` | Immutable stores loaded at startup |
| 4 | `KeywordChildSearch` | Visible baseline ranking without a model |
| 5 | `RetrievalService` | Parent lookup, version checks, deduplication, context budgets |
| 6 | `OllamaChildSearch` | Spring AI `Document`, `EmbeddingModel`, `SimpleVectorStore`, `SearchRequest` |
| 7 | `RagService` | `ChatClient`, evidence prompt, abstention, citation checks |
| 8 | `ApiController` | Request/response flow |

## Configuration and scope

| Setting | Default | Meaning |
|---|---|---|
| `lab.max-child-characters` | 1800 | Child text plus heading path; characters, not tokens |
| `lab.max-parent-characters` | 10000 | Reject larger parents with an actionable message |
| `lab.max-context-characters` | 22000 | Serialized evidence budget; omit whole units |
| `lab.vector-min-score` | 0.15 | Demonstration cosine threshold; not a calibrated confidence score |
| `OLLAMA_BASE_URL` | `http://localhost:11434` | Embedding and generation server |
| `OLLAMA_CHAT_MODEL` | `llama3.2:3b` | Local generation model |
| `OLLAMA_EMBED_MODEL` | `nomic-embed-text` | Local embedding model; review prefixes when changing |

Embedding requests explicitly set `truncate=false`. See the small typed-options adapter and its HTTP test: configuration is checked on the outgoing request, not merely assumed to work.

This learning project supports the Markdown contract in [DOCUMENT-CONTRACT.md](docs/DOCUMENT-CONTRACT.md). PDF/DOCX conversion, OCR, persistent databases, ACLs, reranking, hybrid search, agents, MCP/A2A, and durable workflows are separate extensions. Parent expansion cannot automatically recover exceptions in an unrelated section.

For production, add authorization before search and expansion, atomic source/index lifecycle management, durable stores, model-aware token budgets, and expert-reviewed retrieval/generation evaluation. This app intentionally concentrates on the two requested concepts.

## Tests and troubleshooting

Run `./mvnw clean verify` or `.\mvnw.cmd clean verify`. Tests need no external model or downloaded model weights.

| Tests | Coverage |
|---|---|
| `MarkdownChunkerTest` | Headings, tables/notes, row splitting, lists/code, ranges, overflow, versions |
| `RetrievalServiceTest` | Shared search, parent expansion, deduplication, budget, empty results, stale versions |
| `GoldenRetrievalTest` | Nine synthetic retrieval tasks |
| `RagServiceTest` | Prompt evidence, citation IDs, empty-context abstention, failures, source JSON |
| `ApiIntegrationTest` | Actual Spring Boot HTTP server and JSON endpoints |
| `OllamaTransportIntegrationTest` | Real Spring AI adapters against a local HTTP fixture |

The transport fixture returns synthetic vectors and a canned answer. It validates integration, not real model intelligence. See [TEST-REPORT.md](docs/TEST-REPORT.md) for actual verification and remaining manual checks.

| Symptom | Action |
|---|---|
| Java not found | Install/select JDK 17+ in the terminal and IntelliJ |
| Maven wrapper cannot download | Check network and your organization's proxy configuration |
| Port 8080 is occupied | Stop the other app or use `-Dspring-boot.run.arguments=--server.port=8081` |
| `/api/ask` returns `GENERATION_DISABLED` | Start with the `ollama` profile |
| Ollama startup fails | Check `ollama list`, model names, server URL, and available memory |
| Document changes do not appear | Restart to reload and rebuild |
| Oversized/unsupported block | Follow the document contract; content is never silently cut by the custom chunker |
| Vector search returns irrelevant evidence | Inspect the child hits; tune retrieval on held-out tasks |

Pinned stack: Java 17+, Spring Boot 4.0.9, Spring AI 2.0.2, CommonMark 0.24.0. [Official references](docs/REFERENCES.md).
