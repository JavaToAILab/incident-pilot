# IncidentPilot

**An AI incident copilot for a microservices platform, built one module per article in the [Java to AI](https://medium.com/@abhinav.neo/list/java-to-ai-70943ef97ee9) series.**

Alerts and log events stream in. IncidentPilot summarizes each incident as a structured record, finds similar past incidents and the matching runbook, queries metrics, logs and deploy history through tools, and streams a triage recommendation to a live dashboard. A human approves every action.

New here? Start with [Meet IncidentPilot: An LLM Is a Non-Deterministic Dependency](https://medium.com/@abhinav.neo/meet-incidentpilot-an-llm-is-a-non-deterministic-dependency-97de8825c3c6), which introduces the app and the six design rules it follows.

It's a real-time application on purpose: production AI is mostly integration, reliability, security and cost, and that is where Java engineers already have an edge.

## Where it's going

```
Alert sources ──▶ Alert stream (Kafka) ──▶ Ingest and summarize
                                                   │
                                                   ▼
Knowledge (pgvector) ◀──── Triage agent ────▶ Ops tools (MCP server)
                                │
                                ▼
                         Live dashboard (SSE, human approves)

Production layer: model gateway · guardrails · circuit breakers · evals · OpenTelemetry
```

## Follow along by article

Each build article ends with a git tag. Check out the tag to get exactly the code the article describes:

```bash
git clone https://github.com/JavaToAILab/incident-pilot.git
cd incident-pilot
git checkout article-12
```

| Tag | Article | What it adds |
|---|---|---|
| [`article-03`](https://github.com/JavaToAILab/incident-pilot/tree/article-03) | [Your First LLM Call From Java, Written Like Production Code](https://medium.com/@abhinav.neo/your-first-llm-call-from-java-written-like-production-code-bfc809df2a61) | `llm-client`: the model client with timeouts, bounded retries, typed errors and token tracking |
| [`article-05`](https://github.com/JavaToAILab/incident-pilot/tree/article-05) | [Tokens and Context Windows as Capacity Planning](https://medium.com/@abhinav.neo/tokens-and-context-windows-as-capacity-planning-1626d8652014) | `context-budget`: real token counting, a context budget, and log selection that fits an incident into the window; `llm-client` now sets the context window explicitly |
| [`article-06`](https://github.com/JavaToAILab/incident-pilot/tree/article-06) | [Prompts Are API Contracts](https://medium.com/@abhinav.neo/prompts-are-api-contracts-2af2b2e8a944) | `prompt-contracts`: versioned, immutable prompt files with declared inputs, a lock file, and a prompt ref logged with every model call |
| [`article-07`](https://github.com/JavaToAILab/incident-pilot/tree/article-07) | [Structured Output With Java Records](https://medium.com/@abhinav.neo/structured-output-with-java-records-36e4d02a2c51) | `structured-output`: the model's reply parsed into an `IncidentSummary` record, checked against the logs it came from, repaired once or rejected |
| [`article-08`](https://github.com/JavaToAILab/incident-pilot/tree/article-08) | [Spring AI vs LangChain4j: Choosing IncidentPilot's Framework](https://medium.com/@abhinav.neo/spring-ai-vs-langchain4j-choosing-incidentpilots-framework-c477c928609d) | No new module. [`spikes/`](spikes): the same call built with both frameworks, with tests that record what each sends to Ollama; [ADR 0001](docs/adr/0001-ai-framework.md): Spring AI, at the edges only |
| [`article-09`](https://github.com/JavaToAILab/incident-pilot/tree/article-09) | [Real Time: Streaming Alerts In and Answers Out](https://medium.com/@abhinav.neo/real-time-streaming-alerts-in-and-answers-out-f553ae3f0d83) | `app`: the first runnable IncidentPilot. Alerts and logs in from Kafka, repeated alerts folded into one incident, a bounded pool of model calls, and summaries out to a live dashboard over server-sent events |
| [`article-11`](https://github.com/JavaToAILab/incident-pilot/tree/article-11) | [Embeddings Explained as Database Indexing](https://medium.com/@abhinav.neo/embeddings-explained-as-database-indexing-a3488d7b66d8) | `runbooks`: 20 runbooks split into sections and indexed two ways, by keyword (BM25) and by embedding, with a saved index that refuses to load under a different model or prefixes, and an evaluation of 31 labelled queries. `app`: a Spring AI embedding adapter and `GET /runbooks/search` |
| [`article-12`](https://github.com/JavaToAILab/incident-pilot/tree/article-12) | [Vector Databases for Java Teams: pgvector and the Alternatives](https://medium.com/@abhinav.neo/vector-databases-for-java-teams-pgvector-and-the-alternatives-bcf773593604) | `vectorstore`: one `VectorStore` interface with three implementations (an exact scan, PostgreSQL with pgvector, Lucene's HNSW in process), a benchmark of recall, latency, size and filtered search on 100,000 vectors, and a check that all three give the same answers on the real runbooks. pgvector added to `docker-compose.yml` |
| … | | The rest of the roadmap: RAG over runbooks, tools, MCP, agents, evals, observability |

Future tags are planned, not yet published. This table is updated as each article goes live.

## Modules

| Module | Since | Job |
|---|---|---|
| `llm-client` | Article 3 | The interface the rest of the app depends on, and an Ollama implementation built on the JDK `HttpClient` |
| `context-budget` | Article 5 | Token counting (heuristic and a real BPE tokenizer), a context budget, and an incident context builder that collapses repeated log messages and keeps errors and their causes first |
| `prompt-contracts` | Article 6 | Prompt templates as versioned contracts: declared variables checked at load and render time, released versions locked by SHA-256, and a ref such as `incident-summary@v2#edd77dee` on every request |
| `structured-output` | Article 7 | A JSON contract generated from a Java record (schema out, strict parser in), checks against the input (quoted evidence must really be in the logs), one repair call, and a sealed outcome type: accepted, rejected or unavailable |
| `runbooks` | Article 11 | Runbooks as Markdown, chunked by section; an `Embedder` interface and an `EmbeddingSpace` (model, dimensions, prefixes) that every saved index is checked against; exact cosine search, BM25 keyword search, a hybrid of the two, and a retrieval evaluation (hit@1, hit@3, MRR) |
| `vectorstore` | Article 12 | Where embeddings live: an exact scan, `PgVectorStore` (HNSW, IVFFlat or none; filters as SQL; iterative scans; the embedding space recorded in the database and checked on open) and `LuceneHnswStore`; `StoreSearcher` puts any of them behind Article 11's retrieval evaluation |
| `app` | Article 9 | The Spring Boot application. Kafka listeners that never wait for the model, a per-service window of recent log lines, alert coalescing, a model-call bulkhead, the Spring AI adapter behind `LlmClient` (ADR 0001), and `GET /incidents/stream` for server-sent events |

## Decisions

Architecture decisions are recorded in [`docs/adr`](docs/adr). [ADR 0001](docs/adr/0001-ai-framework.md) chooses Spring AI for transport and integrations, while IncidentPilot keeps its own prompt and output contracts.

## Changing a prompt

Prompts live in `prompt-contracts/src/main/resources/prompts/<id>/v<n>.prompt` and are treated like a published API version: once released, a version never changes.

1. Copy the latest version to the next number (`v2.prompt` to `v3.prompt`) and bump `version:` in its header.
2. Declare every `{{placeholder}}` the new body uses in `variables:`. Undeclared or unused variables fail at load time.
3. Run `mvn -q -pl prompt-contracts exec:java -Dexec.args=--lock` from the repo root and add the new line to `prompts.lock`.
4. Callers get the latest version by id, or pin one (`incident-summary@2`). Every request logs which one it used.

Editing a released file instead fails the build: its hash no longer matches the lock.

## Run it

Requirements: Java 21, Maven, and [Ollama](https://ollama.com) for a local model. No API key needed.

```bash
ollama pull llama3.2
mvn test                                   # runs against a fake model server, no Ollama needed
mvn -q install -DskipTests                 # build all modules once
mvn -q -pl llm-client exec:java -Dexec.args="Summarize: payment-service p99 latency jumped to 4s after deploy 1.42"
mvn -q -pl context-budget exec:java        # token report on a sample incident: chars per token, what fits in 4K / 8K / 32K
mvn -q -pl prompt-contracts exec:java      # every released prompt version: inputs, token cost, and the rendered system prompt
mvn -q -pl structured-output exec:java     # common ways a reply breaks the JSON contract, and what the pipeline does with each
mvn -q -pl structured-output exec:java -Dexec.args="--live 20 0.7"   # 20 real calls per mode to your local model, outcomes counted
```

Configuration is through environment variables (`LLM_BASE_URL`, `LLM_MODEL`, `LLM_CONTEXT_WINDOW`, timeouts, retry attempts); see `LlmConfig`.

### The application (Article 9)

It needs a Kafka broker on `localhost:9092`. Either start one with Docker, or run one inside a JVM:

```bash
docker compose up -d                       # Kafka 4.4 in KRaft mode
# or, without Docker:
mvn -q -pl app exec:java -Dexec.mainClass=io.github.javatoailab.incidentpilot.app.LocalKafka

mvn -q -pl app spring-boot:run             # then open http://localhost:8080
```

Alerts go to `incident.alerts` as JSON, keyed by service; log lines go to `incident.logs` as plain text, keyed by service:

```json
{"service":"payment-service","title":"p99 latency above 2s for 5 minutes","description":"p99 2.8s","fired_at":"2026-11-03T02:13:00Z"}
```

To see it under load without setting anything up, the storm report starts its own broker and the application, sends three services' logs and 24 alerts in 12 seconds, and measures what the dashboard would show, with alert coalescing on and then off:

```bash
mvn -q -pl app exec:java                                   # against your local Ollama
mvn -q -pl app exec:java -Dexec.args="--fake 8"            # a fake model that takes 8 s per call
mvn -q -pl app exec:java -Dexec.args="--only on --hold"    # keep it running and watch http://localhost:8080
```

Settings are under `incident-pilot.*` in `app/src/main/resources/application.yml`; model transport is configured through Spring AI (`spring.ai.ollama.*`, `spring.ai.retry.*`).

### Runbook search (Article 11)

```bash
ollama pull nomic-embed-text               # the embedding model the application uses
ollama pull all-minilm                     # only for the comparison in the evaluation
mvn -q -pl app exec:java -Dexec.mainClass=io.github.javatoailab.incidentpilot.app.RunbookEvalReport
curl "http://localhost:8080/runbooks/search?q=No+space+left+on+device&k=3"
```

The application builds the runbook index in the background after it starts and saves it to `incident-pilot.runbooks.index-file`. On the next start the saved index is reused if its model, dimensions, prefixes and runbooks still match; otherwise it is rebuilt.

### Vector stores (Article 12)

```bash
docker compose up -d pgvector              # PostgreSQL 18 with pgvector 0.8.7 on localhost:5432
export PGVECTOR_URL="jdbc:postgresql://localhost:5432/pilot?user=postgres&password=pilot"
mvn -q install -DskipTests
MAVEN_OPTS="-Xmx3g --add-modules jdk.incubator.vector" mvn -q -pl vectorstore exec:java -Drows=100000
mvn -q -pl app exec:java -Dexec.mainClass=io.github.javatoailab.incidentpilot.app.RunbookStoreReport
mvn -q -pl vectorstore test                # the pgvector tests run only when PGVECTOR_URL is set
```

The benchmark loads the same vectors into every store and reports recall against the exact scan, latency, build time, size, and what happens with a `WHERE service = ...` filter. `--add-modules jdk.incubator.vector` lets Lucene use SIMD instructions; without it Lucene falls back to plain Java loops and says so in a warning.

Part of [JavaToAILab](https://github.com/JavaToAILab). Questions, corrections and "you got this wrong" are welcome as issues.
