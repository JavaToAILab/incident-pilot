package io.github.javatoailab.incidentpilot.app;

import io.github.javatoailab.incidentpilot.structured.IncidentSummarizer;
import io.github.javatoailab.incidentpilot.structured.SummaryOutcome;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * A bulkhead around the model. A fixed number of model calls run at once, a fixed number of incidents
 * may wait, and anything beyond that is skipped and says so, instead of piling up in an unbounded
 * queue where the last summary would arrive long after anyone could use it.
 *
 * <p>The limit is about the model, not this JVM: a local Ollama serves a few requests at a time, and a
 * hosted model has a rate limit. More threads would only queue in a place that can't be seen.
 */
@Component
public class SummaryWorker {

    private static final System.Logger LOG = System.getLogger(SummaryWorker.class.getName());

    private final IncidentSummarizer summarizer;
    private final LogWindow logs;
    private final IncidentEvents events;
    private final Clock clock;
    private final int queueCapacity;
    private final ThreadPoolExecutor pool;

    public SummaryWorker(IncidentSummarizer summarizer, LogWindow logs, IncidentEvents events, Clock clock,
                         PilotProperties properties) {
        this.summarizer = summarizer;
        this.logs = logs;
        this.events = events;
        this.clock = clock;
        int threads = properties.summaries().maxConcurrent();
        this.queueCapacity = properties.summaries().queueCapacity();
        this.pool = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(1, queueCapacity)),
                Thread.ofPlatform().name("summary-", 1).factory(),
                new ThreadPoolExecutor.AbortPolicy());
    }

    void submit(Incident incident) {
        incident.queued();
        try {
            pool.execute(() -> summarize(incident));
            // Published under the incident's lock, and only if no worker has started it yet, so a
            // browser never sees "queued" arrive after "started".
            synchronized (incident) {
                if (incident.status() == Incident.Status.QUEUED) {
                    events.publish("summary.queued", incident);
                }
            }
        } catch (RejectedExecutionException e) {
            synchronized (incident) {
                incident.skipped("summary queue full (" + queueCapacity + " incidents already waiting)",
                        clock.instant());
                events.publish("summary.skipped", incident);
            }
            LOG.log(System.Logger.Level.WARNING, "incident.summary skipped id={0} reason=queue_full", incident.id());
        }
    }

    private void summarize(Incident incident) {
        if (Thread.currentThread().isInterrupted()) {
            return;
        }
        // The logs are read now, not when the alert arrived: the settle delay and any time in the queue
        // give late lines a chance to land.
        List<String> lines = logs.snapshot(incident.alert().service());
        synchronized (incident) {
            incident.started(lines.size(), clock.instant());
            events.publish("summary.started", incident);
        }
        SummaryOutcome outcome;
        try {
            outcome = summarizer.summarize(incident.alert(), lines);
        } catch (RuntimeException e) {
            // A context that can't fit the budget, for example. Report it; never kill the worker thread.
            outcome = new SummaryOutcome.Unavailable(e.getClass().getSimpleName() + ": " + e.getMessage(), 0);
        }
        String event = switch (outcome) {
            case SummaryOutcome.Accepted a -> "summary.accepted";
            case SummaryOutcome.Rejected r -> "summary.rejected";
            case SummaryOutcome.Unavailable u -> "summary.unavailable";
        };
        synchronized (incident) {
            incident.finished(outcome, clock.instant());
            events.publish(event, incident);
        }
    }

    int waiting() {
        return pool.getQueue().size();
    }

    @PreDestroy
    void close() {
        pool.shutdownNow();
    }
}
