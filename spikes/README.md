# Framework spikes (Article 8)

Two throwaway implementations of the same call, used to choose IncidentPilot's AI framework. The decision and its reasons are in [docs/adr/0001-ai-framework.md](../docs/adr/0001-ai-framework.md).

| Spike | Framework | What it builds |
|---|---|---|
| `spring-ai` | Spring AI 2.1.0 (`spring-ai-ollama`, `ChatClient`), without Spring Boot | `SpringAiSummarizer` |
| `langchain4j` | LangChain4j 1.24.0 (`langchain4j-ollama`, AI Services) | `LangChain4jSummarizer` |

Both send the same request as the hand-built path: prompt `incident-summary@v2` from Article 6, the sample incident built by Article 5's context builder, and the `IncidentSummary` record from Article 7.

They are deliberately **outside the main build**, so neither framework's dependency management leaks into the application. Build the application first, then each spike on its own:

```bash
mvn -q install -DskipTests                 # from the repo root
mvn -f spikes/spring-ai/pom.xml test
mvn -f spikes/langchain4j/pom.xml test
```

The tests run against `FakeOllama`, a stand-in for Ollama's `/api/chat` that records every request body. They are characterization tests: each one pins down something the framework actually does on the wire, so a framework upgrade that changes the behavior fails a test instead of changing IncidentPilot silently.

To try each one against a real local model (Ollama with `llama3.2`):

```bash
cd spikes/spring-ai && mvn -q compile exec:java -Dexec.args=5
cd spikes/langchain4j && mvn -q compile exec:java -Dexec.args=5
```
