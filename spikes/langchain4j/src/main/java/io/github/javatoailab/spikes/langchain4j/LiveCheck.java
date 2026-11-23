package io.github.javatoailab.spikes.langchain4j;

import io.github.javatoailab.incidentpilot.context.Alert;
import io.github.javatoailab.incidentpilot.context.ContextBudget;
import io.github.javatoailab.incidentpilot.context.JTokkitTokenCounter;
import io.github.javatoailab.incidentpilot.llm.ChatRequest;
import io.github.javatoailab.incidentpilot.prompt.IncidentSummaryPrompt;
import io.github.javatoailab.incidentpilot.prompt.PromptRegistry;
import io.github.javatoailab.incidentpilot.structured.IncidentSummary;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Sends the sample incident to a real Ollama the framework's way, N times, and counts how often the
 * reply binds to IncidentSummary. Run: {@code mvn -q compile exec:java -Dexec.args=5}
 */
public final class LiveCheck {

    public static void main(String[] args) throws IOException {
        int runs = args.length > 0 ? Integer.parseInt(args[0]) : 5;
        String baseUrl = System.getenv().getOrDefault("LLM_BASE_URL", "http://localhost:11434");
        String model = System.getenv().getOrDefault("LLM_MODEL", "llama3.2");
        List<String> logs;
        try (InputStream in = LiveCheck.class.getClassLoader().getResourceAsStream("samples/payment-service-incident.log")) {
            logs = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
        ChatRequest request = new IncidentSummaryPrompt(PromptRegistry.load(), "incident-summary", new JTokkitTokenCounter(),
                ContextBudget.defaults()).request(new Alert("payment-service", "p99 latency above 2s for 5 minutes",
                "POST /v2/payments p99 latency 2.8s, error rate 4.1%", Instant.parse("2026-11-03T02:13:00Z")), logs);

        LangChain4jSummarizer summarizer = new LangChain4jSummarizer(baseUrl, model, 8192, true);
        Map<String, Integer> outcomes = new TreeMap<>();
        for (int i = 0; i < runs; i++) {
            long start = System.nanoTime();
            String outcome;
            try {
                IncidentSummary s = summarizer.summarize(request.systemPrompt(), request.userMessage()).summary();
                outcome = "bound: severity=" + s.severity() + " confidence=" + s.confidence();
            } catch (RuntimeException e) {
                String m = String.valueOf(e.getMessage());
                outcome = "failed: " + m.substring(0, Math.min(160, m.length())).replaceAll("\\s+", " ");
            }
            System.out.printf("run %d (%.1f s): %s%n", i + 1, (System.nanoTime() - start) / 1e9, outcome);
            outcomes.merge(outcome.startsWith("bound") ? "bound" : outcome, 1, Integer::sum);
        }
        System.out.println("LangChain4j, schema sent to Ollama: " + outcomes);
    }
}
