package io.github.javatoailab.incidentpilot.app;

import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * An alert storm, measured from the outside: what a person watching the dashboard would see.
 *
 * <p>Starts a Kafka broker in this JVM, starts IncidentPilot against it, connects to the event stream
 * like a browser, sends three services' logs and then 24 alerts in about 12 seconds (three real
 * problems, each alert repeating), and waits until every incident has an outcome. It does this once
 * with coalescing on and once with it off, so the two can be compared on the same input.
 *
 * <pre>
 * mvn -q -pl app exec:java                                  # real Ollama (LLM_BASE_URL, LLM_MODEL)
 * mvn -q -pl app exec:java -Dexec.args="--fake 8"           # fake model, 8 s per call
 * mvn -q -pl app exec:java -Dexec.args="--only on --hold"   # then open http://localhost:8080
 * </pre>
 */
public final class StormReport {

    private static final Set<String> FINAL = Set.of("SUMMARIZED", "REJECTED", "UNAVAILABLE", "SKIPPED");

    /** One alert in the storm: when (ms after the start), which service, which rule. */
    record Planned(long atMillis, String service, String title, String description) {
    }

    static List<Planned> storm() {
        List<Planned> plan = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            plan.add(new Planned(i * 1000L, "payment-service", "p99 latency above 2s for 5 minutes",
                    "POST /v2/payments p99 latency 2.8s, error rate 4.1%"));
        }
        for (int i = 0; i < 8; i++) {
            plan.add(new Planned(500 + i * 1500L, "checkout-service", "checkout error rate above 5%",
                    "POST /v1/checkout 502 rate 9.7% over 5 minutes"));
        }
        for (int i = 0; i < 4; i++) {
            plan.add(new Planned(1500 + i * 3000L, "inventory-service", "disk usage above 90% on /var/lib/inventory",
                    "inventory-service-7f9c8d5d4-2hm6x /var/lib/inventory 94% used"));
        }
        plan.sort(Comparator.comparingLong(Planned::atMillis));
        return plan;
    }

    public static void main(String[] args) throws Exception {
        List<String> argList = List.of(args);
        Integer fakeSeconds = argList.contains("--fake") ? Integer.parseInt(argList.get(argList.indexOf("--fake") + 1)) : null;
        String only = argList.contains("--only") ? argList.get(argList.indexOf("--only") + 1) : null;
        boolean hold = argList.contains("--hold");

        EmbeddedKafkaKraftBroker broker = new EmbeddedKafkaKraftBroker(1, 3);
        broker.afterPropertiesSet();
        FakeOllama fake = fakeSeconds == null ? null : new FakeOllama().latency(Duration.ofSeconds(fakeSeconds));
        try {
            String model = fake != null ? "fake model, " + fakeSeconds + " s per call"
                    : System.getenv().getOrDefault("LLM_MODEL", "llama3.2") + " on Ollama";
            System.out.println("Alert storm: " + storm().size() + " alerts in 12 s from 3 services, " + model);
            System.out.println();
            List<String> results = new ArrayList<>();
            for (boolean coalesce : new boolean[] {true, false}) {
                if (only != null && only.equals("on") != coalesce) {
                    continue;
                }
                results.add(run(broker.getBrokersAsString(), fake, coalesce, hold && only != null));
            }
            System.out.println();
            results.forEach(System.out::println);
        } finally {
            if (fake != null) {
                fake.close();
            }
            broker.destroy();
        }
    }

    private static String run(String brokers, FakeOllama fake, boolean coalesce, boolean hold) throws Exception {
        String mode = coalesce ? "coalescing on" : "coalescing off";
        String prefix = coalesce ? "storm-on" : "storm-off";
        Map<String, Object> props = new HashMap<>();
        props.put("spring.kafka.bootstrap-servers", brokers);
        props.put("incident-pilot.topics.alerts", prefix + ".alerts");
        props.put("incident-pilot.topics.logs", prefix + ".logs");
        props.put("incident-pilot.coalesce.enabled", coalesce);
        props.put("server.port", hold ? 8080 : 0);
        props.put("logging.level.root", "warn");
        props.put("spring.main.banner-mode", "off");
        if (fake != null) {
            props.put("spring.ai.ollama.base-url", fake.baseUrl());
        }

        // As command-line arguments: SpringApplicationBuilder.properties() would be overridden by application.yml.
        String[] commandLine = props.entrySet().stream().map(e -> "--" + e.getKey() + "=" + e.getValue()).toArray(String[]::new);
        try (ConfigurableApplicationContext app = new SpringApplicationBuilder(IncidentPilotApplication.class)
                .run(commandLine);
             KafkaProducer<String, String> producer = producer(brokers)) {
            int port = app.getEnvironment().getProperty("local.server.port", Integer.class);
            IncidentTracker tracker = app.getBean(IncidentTracker.class);
            LogWindow window = app.getBean(LogWindow.class);
            try (SseClient sse = new SseClient("http://localhost:" + port + "/incidents/stream")) {
                sse.await(e -> e.name().equals("snapshot"), 1, Duration.ofSeconds(30));

                // Logs first, so the window is full when the alerts arrive, as it would be in production.
                Map<String, List<String>> logs = new TreeMap<>(Map.of(
                        "payment-service", resource("samples/payment-service-incident.log"),
                        "checkout-service", resource("scenario/checkout-service.log"),
                        "inventory-service", resource("scenario/inventory-service.log")));
                logs.forEach((service, lines) -> lines.forEach(line ->
                        producer.send(new ProducerRecord<>(prefix + ".logs", service, line))));
                producer.flush();
                long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
                while (logs.entrySet().stream().anyMatch(e -> window.size(e.getKey()) < e.getValue().size())) {
                    if (System.nanoTime() > deadline) {
                        throw new IllegalStateException("logs were not consumed within 60 s");
                    }
                    Thread.sleep(50);
                }

                // The storm.
                Instant start = Instant.now();
                for (Planned p : storm()) {
                    long wait = p.atMillis() - Duration.between(start, Instant.now()).toMillis();
                    if (wait > 0) {
                        Thread.sleep(wait);
                    }
                    String json = "{\"service\":\"%s\",\"title\":\"%s\",\"description\":\"%s\",\"fired_at\":\"%s\"}"
                            .formatted(p.service(), p.title(), p.description(), Instant.now());
                    producer.send(new ProducerRecord<>(prefix + ".alerts", p.service(), json));
                    producer.flush();
                }

                // Wait for every incident to have an outcome.
                deadline = System.nanoTime() + Duration.ofMinutes(30).toNanos();
                while (true) {
                    List<IncidentView> views = tracker.views();
                    if (views.size() >= (coalesce ? 3 : storm().size())
                            && views.stream().allMatch(v -> FINAL.contains(v.status()))) {
                        break;
                    }
                    if (System.nanoTime() > deadline) {
                        throw new IllegalStateException("incidents still open after 30 minutes: " + views);
                    }
                    Thread.sleep(200);
                }
                Thread.sleep(300); // let the last events reach the stream
                String report = report(mode, start, sse.events(), tracker.views());
                System.out.println(report);
                if (hold) {
                    System.out.println("Dashboard: http://localhost:8080  (Ctrl+C to stop)");
                    Thread.sleep(Long.MAX_VALUE);
                }
                return report;
            }
        }
    }

    private static String report(String mode, Instant start, List<SseClient.Event> events, List<IncidentView> views) {
        Map<String, Instant> opened = new HashMap<>();
        Map<String, Instant> finished = new HashMap<>();
        Map<String, Instant> accepted = new HashMap<>();
        for (SseClient.Event e : events) {
            switch (e.name()) {
                case "incident.opened" -> opened.putIfAbsent(e.incidentId(), e.receivedAt());
                case "summary.accepted" -> {
                    finished.putIfAbsent(e.incidentId(), e.receivedAt());
                    accepted.putIfAbsent(e.incidentId(), e.receivedAt());
                }
                case "summary.rejected", "summary.unavailable", "summary.skipped" ->
                        finished.putIfAbsent(e.incidentId(), e.receivedAt());
                default -> {
                }
            }
        }
        int modelCalls = views.stream().mapToInt(v -> v.modelCalls() == null ? 0 : v.modelCalls()).sum();
        Map<String, Long> outcomes = new TreeMap<>();
        views.forEach(v -> outcomes.merge(v.status().toLowerCase(), 1L, Long::sum));
        long repaired = views.stream().filter(v -> v.status().equals("SUMMARIZED") && !v.problems().isEmpty()).count();

        List<Long> toOpened = opened.values().stream().map(t -> Duration.between(start, t).toMillis()).sorted().toList();
        List<Long> perIncident = new ArrayList<>();
        List<Long> modelTime = new ArrayList<>();
        for (IncidentView v : views) {
            if (v.finishedMillis() != null && !v.status().equals("SKIPPED")) {
                perIncident.add(v.finishedMillis());
                if (v.waitedMillis() != null) {
                    modelTime.add(v.finishedMillis() - v.waitedMillis());
                }
            }
        }
        perIncident.sort(null);
        modelTime.sort(null);
        long firstSummary = accepted.values().stream().map(t -> Duration.between(start, t).toMillis()).min(Long::compare).orElse(-1L);
        long lastOutcome = finished.values().stream().map(t -> Duration.between(start, t).toMillis()).max(Long::compare).orElse(-1L);
        long usable = views.stream().filter(v -> v.status().equals("SUMMARIZED")).count();

        StringBuilder out = new StringBuilder();
        out.append("== ").append(mode).append(" ==\n");
        out.append("  alerts sent                       ").append(storm().size()).append('\n');
        out.append("  incidents opened                  ").append(views.size()).append('\n');
        out.append("  model calls                       ").append(modelCalls).append('\n');
        out.append("  outcomes                          ").append(outcomes)
                .append(repaired > 0 ? " (" + repaired + " after a repair)" : "").append('\n');
        out.append("  first event on the stream        ").append(seconds(toOpened.isEmpty() ? -1 : toOpened.getFirst()))
                .append(" after the first alert\n");
        out.append("  first accepted summary            ").append(seconds(firstSummary)).append('\n');
        out.append("  every incident has an outcome     ").append(seconds(lastOutcome)).append('\n');
        out.append("  alert to outcome, per incident    median ").append(seconds(median(perIncident)))
                .append(", worst ").append(seconds(perIncident.isEmpty() ? -1 : perIncident.getLast())).append('\n');
        out.append("  model time per summary            median ").append(seconds(median(modelTime)))
                .append(" (including any repair call)\n");
        out.append("  summaries usable by the end       ").append(usable).append(" of ").append(views.size()).append('\n');
        views.forEach(v -> out.append("    ").append(v.id()).append(' ').append(v.service()).append(' ')
                .append(v.status().toLowerCase()).append(" alerts=").append(v.alertCount())
                .append(v.finishedMillis() == null ? "" : " outcome_at=" + seconds(v.finishedMillis()))
                .append(v.modelCalls() == null ? "" : " calls=" + v.modelCalls())
                .append(v.summary() == null ? "" : " severity=" + v.summary().severity()
                        + " component=\"" + v.summary().suspectedComponent() + "\"")
                .append(v.problems().isEmpty() ? "" : " problems=" + v.problems())
                .append(v.reason() == null ? "" : " reason=\"" + v.reason() + "\"").append('\n'));
        return out.toString();
    }

    private static long median(List<Long> sorted) {
        return sorted.isEmpty() ? -1 : sorted.get(sorted.size() / 2);
    }

    private static String seconds(long millis) {
        return millis < 0 ? "n/a" : "%.1f s".formatted(millis / 1000.0);
    }

    private static KafkaProducer<String, String> producer(String brokers) {
        return new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers,
                ProducerConfig.ACKS_CONFIG, "all",
                ProducerConfig.LINGER_MS_CONFIG, 0),
                new StringSerializer(), new StringSerializer());
    }

    private static List<String> resource(String path) {
        try (InputStream in = StormReport.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().filter(l -> !l.isBlank()).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
