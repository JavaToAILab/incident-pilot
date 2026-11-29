# ADR 0001: Spring AI as IncidentPilot's AI framework, at the edges only

**Status:** Accepted (Article 8)

## Context

Articles 3 to 7 built IncidentPilot's model access by hand: an Ollama client (`llm-client`), context budgeting (`context-budget`), versioned prompts (`prompt-contracts`) and a validated output contract (`structured-output`). The roadmap now needs things that are expensive to hand-build: a Spring Boot application with Kafka and server-sent events (Article 9), embeddings and a pgvector store (Articles 11 to 13), an MCP server for ops tools, and OpenTelemetry tracing.

The two mainstream Java options are Spring AI and LangChain4j. Both were tried on the same call, with the same prompt, context and output record, in [`spikes/`](../../spikes). The spikes' tests record what each framework actually sends to Ollama.

## What the spikes showed

| | Spring AI 2.1.0 | LangChain4j 1.24.0 |
|---|---|---|
| Libraries for Ollama + chat API | 38 jars, 21 MB | 11 jars, 5.5 MB |
| JSON library | Jackson 3 | Jackson 2 (same as IncidentPilot) |
| Ran next to IncidentPilot's modules unchanged | No: needed `jackson-annotations` pinned to 2.21 | Yes |
| Sends `temperature`, `num_ctx`, `num_predict` as configured | Yes | Yes |
| Default structured output | Appends format instructions to the **user message** | Appends format instructions to the **user message** |
| With the schema sent to Ollama | Schema from the record; ignores `@JsonProperty` on enum constants | Schema from the record; ignores `@JsonProperty` on components; `required: []` |
| Real model, framework's own schema and parser, 5 runs binding to `IncidentSummary` | 0 of 5 (schema demands `"LOW"`, parser accepts only `"low"`) | 5 of 5 |
| Real model, IncidentPilot's `JsonContract` schema and parser, 5 runs | 5 of 5 | not tried |
| Parse failure message | Names the field | Contains the whole model reply |
| Spring Boot 4 starters, pgvector, MCP server | Released (GA) | Released as `-beta` modules |

Neither framework's structured-output support agreed with prompt v2, which asks for `suspected_component` and lower-case confidence. Each derives a schema from the Java record by its own rules, and in each case the schema, the parser or the prompt disagreed with the other two.

## Decision

Use **Spring AI**, and only at the edges:

- **Spring AI owns transport and integration:** model clients, Boot configuration, retries, Micrometer observations, embeddings, the pgvector store and the MCP server.
- **IncidentPilot owns its contracts:** prompts stay in `prompt-contracts` (versioned and locked), output schemas come from `JsonContract`, and replies are parsed and checked by `structured-output`. The framework's `entity(...)` conversion is not used for anything IncidentPilot acts on.
- **The rest of the code depends on IncidentPilot's interfaces** (`LlmClient` and the summarizer), not on `ChatClient`. The Spring AI adapter is the only place that imports it.

The spike's `summarizeWithOurContract` shows the shape: Spring AI carries IncidentPilot's own schema to Ollama and returns text, and `JsonContract` decides whether it is valid.

## Why not LangChain4j

LangChain4j did better on this call: a quarter of the footprint, no dependency conflict, and its structured output bound every real reply. If IncidentPilot were a plain Java service, or ran on Quarkus or Micronaut, it would be the choice.

It loses on the roadmap, not on this call. The next articles are a Spring Boot application, a pgvector store, an MCP server and OpenTelemetry tracing, and Spring AI ships all four as released modules on the same Boot line the application will use. LangChain4j's Boot 4 starters, pgvector store and MCP support are still published as betas. Its better structured output matters less under this decision, because IncidentPilot does not hand its contract to either framework.

## Consequences

- One pinned dependency (`jackson-annotations` 2.21) while IncidentPilot's own modules stay on Jackson 2. *Update, Article 9:* the modules moved to Jackson 2.21 and JUnit 6, the versions Spring Boot 4.2 manages, so the application needs no pin.
- Neither framework's defaults are trusted: the spikes' characterization tests stay in the repo, and a framework upgrade that changes what goes on the wire fails a test.
- The adapter must not let format instructions into the user message (Article 6's rule), and must not log parse failures with the reply text in them.

## What would change this decision

- IncidentPilot leaves Spring Boot.
- LangChain4j's Boot 4, pgvector and MCP modules reach a stable release, and Spring AI's integration stops being an advantage.
- The edges-only rule turns out to cost more code than it saves. Then the framework is not earning its 21 MB, and the hand-built client from Article 3 is reconsidered.
