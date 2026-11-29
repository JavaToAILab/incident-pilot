package io.github.javatoailab.incidentpilot.app;

import io.github.javatoailab.incidentpilot.context.Alert;
import io.github.javatoailab.incidentpilot.llm.ChatResponse;
import io.github.javatoailab.incidentpilot.prompt.IncidentSummaryPrompt;
import io.github.javatoailab.incidentpilot.prompt.PromptRegistry;
import io.github.javatoailab.incidentpilot.context.ContextBudget;
import io.github.javatoailab.incidentpilot.context.HeuristicTokenCounter;
import io.github.javatoailab.incidentpilot.structured.IncidentSummarizer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncidentTrackerTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-03T02:13:00Z"));
    private final CountDownLatch release = new CountDownLatch(1);
    private SummaryWorker worker;

    @AfterEach
    void stop() {
        release.countDown();
        if (worker != null) {
            worker.close();
        }
    }

    @Test
    void aRepeatWithinTheWindowJoinsTheOpenIncident() {
        IncidentTracker tracker = tracker(true, 1, 10);
        Incident first = tracker.onAlert(alert("payment-service", "p99 latency above 2.8s"));
        clock.advance(Duration.ofMinutes(9));
        Incident repeat = tracker.onAlert(alert("payment-service", "p99 latency above 3.1s"));

        assertSame(first, repeat, "numbers in the title don't make it a different alert");
        assertEquals(2, first.view().alertCount());
    }

    @Test
    void aRepeatAfterAQuietWindowOpensANewIncident() {
        IncidentTracker tracker = tracker(true, 1, 10);
        Incident first = tracker.onAlert(alert("payment-service", "p99 latency above 2s"));
        clock.advance(Duration.ofMinutes(11));
        Incident later = tracker.onAlert(alert("payment-service", "p99 latency above 2s"));

        assertNotEquals(first.id(), later.id());
    }

    @Test
    void differentServicesOrTitlesAreDifferentIncidents() {
        IncidentTracker tracker = tracker(true, 1, 10);
        Incident a = tracker.onAlert(alert("payment-service", "p99 latency above 2s"));
        Incident b = tracker.onAlert(alert("checkout-service", "p99 latency above 2s"));
        Incident c = tracker.onAlert(alert("payment-service", "error rate above 5%"));

        assertEquals(3, List.of(a.id(), b.id(), c.id()).stream().distinct().count());
    }

    @Test
    void withCoalescingOffEveryAlertIsItsOwnIncident() {
        IncidentTracker tracker = tracker(false, 1, 10);
        for (int i = 0; i < 5; i++) {
            tracker.onAlert(alert("payment-service", "p99 latency above 2s"));
        }
        assertEquals(5, tracker.views().size());
    }

    /**
     * The bulkhead: one call in flight, two waiting, and the rest skipped at once, instead of joining an
     * unbounded queue they would leave long after the incident was over.
     */
    @Test
    void whenTheQueueIsFullTheSummaryIsSkippedAndSaysWhy() throws Exception {
        IncidentTracker tracker = tracker(false, 1, 2);
        for (int i = 0; i < 5; i++) {
            tracker.onAlert(alert("service-" + i, "error rate above 5%"));
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (tracker.views().stream().filter(v -> !v.status().equals("SETTLING")).count() < 5) {
            assertTrue(System.nanoTime() < deadline, "all five should be submitted: " + tracker.views());
            Thread.sleep(10);
        }
        List<String> statuses = tracker.views().stream().map(IncidentView::status).toList();
        assertEquals(1, statuses.stream().filter("SUMMARIZING"::equals).count(), statuses.toString());
        assertEquals(2, statuses.stream().filter("QUEUED"::equals).count(), statuses.toString());
        assertEquals(2, statuses.stream().filter("SKIPPED"::equals).count(), statuses.toString());
        IncidentView skipped = tracker.views().stream().filter(v -> v.status().equals("SKIPPED")).findFirst().orElseThrow();
        assertEquals("summary queue full (2 incidents already waiting)", skipped.reason());
    }

    private IncidentTracker tracker(boolean coalesce, int maxConcurrent, int queueCapacity) {
        PilotProperties properties = TestProperties.with(2000, Duration.ofMinutes(15), coalesce,
                Duration.ofMinutes(10), Duration.ZERO, maxConcurrent, queueCapacity);
        PromptRegistry registry = PromptRegistry.load();
        IncidentSummaryPrompt prompt = new IncidentSummaryPrompt(registry, "incident-summary",
                new HeuristicTokenCounter(), ContextBudget.defaults());
        // A model that never answers until the test ends, so calls stay in flight.
        IncidentSummarizer summarizer = new IncidentSummarizer(request -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new ChatResponse("{}", "test", 0, 0, "stop", Duration.ZERO, 1);
        }, registry, prompt, false);
        IncidentEvents events = new IncidentEvents();
        worker = new SummaryWorker(summarizer, new LogWindow(properties, clock), events, clock, properties);
        return new IncidentTracker(properties, worker, events, clock);
    }

    private Alert alert(String service, String title) {
        return new Alert(service, title, "", clock.instant());
    }
}
