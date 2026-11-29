package io.github.javatoailab.incidentpilot.app;

import io.github.javatoailab.incidentpilot.context.Alert;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Decides whether an alert is a new incident or a repeat of an open one, and schedules the summary.
 *
 * <p>Monitoring systems repeat themselves: the same alert fires again on every evaluation until it
 * resolves, and several rules fire for one underlying fault. Each new incident costs a model call that
 * takes seconds and uses a scarce slot, so a repeat of an open incident joins it instead. It updates
 * the dashboard and costs nothing.
 *
 * <p>This runs on the Kafka listener thread, so it does nothing slow: no model call, no I/O. The summary
 * is scheduled on another thread after a short settle delay.
 */
@Component
public class IncidentTracker {

    private static final Pattern NUMBER = Pattern.compile("\\d+(\\.\\d+)?");

    /** Incidents kept for the dashboard; the oldest are forgotten after this. Persistence comes later. */
    static final int MAX_INCIDENTS = 500;

    private final PilotProperties.Coalesce coalesce;
    private final SummaryWorker worker;
    private final IncidentEvents events;
    private final Clock clock;
    private final Map<String, Incident> incidents = new LinkedHashMap<>();
    private final Map<String, Incident> openByFingerprint = new HashMap<>();
    private final ScheduledExecutorService settler = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("incident-settle").daemon().factory());
    private int sequence;

    public IncidentTracker(PilotProperties properties, SummaryWorker worker, IncidentEvents events, Clock clock) {
        this.coalesce = properties.coalesce();
        this.worker = worker;
        this.events = events;
        this.clock = clock;
    }

    /** @return the incident the alert opened or joined */
    public Incident onAlert(Alert alert) {
        Instant now = clock.instant();
        Incident incident;
        synchronized (this) {
            String fingerprint = fingerprint(alert);
            Incident open = coalesce.enabled() ? openByFingerprint.get(fingerprint) : null;
            if (open != null && !now.isAfter(open.lastAlertAt().plus(coalesce.window()))) {
                synchronized (open) {
                    open.repeat(now);
                    events.publish("incident.updated", open);
                }
                return open;
            } else {
                incident = new Incident("INC-%04d".formatted(++sequence), fingerprint, alert, now);
                incidents.put(incident.id(), incident);
                openByFingerprint.put(fingerprint, incident);
                if (incidents.size() > MAX_INCIDENTS) {
                    Incident oldest = incidents.values().iterator().next();
                    incidents.remove(oldest.id());
                    openByFingerprint.remove(oldest.fingerprint(), oldest);
                }
            }
        }
        events.publish("incident.opened", incident);
        Duration settle = coalesce.settle();
        settler.schedule(() -> worker.submit(incident), settle.toMillis(), TimeUnit.MILLISECONDS);
        return incident;
    }

    public synchronized List<IncidentView> views() {
        List<IncidentView> views = new ArrayList<>(incidents.size());
        for (Incident incident : incidents.values()) {
            views.add(incident.view());
        }
        return views;
    }

    /**
     * Same service and same alert title, with numbers masked so "p99 above 2.8s" and "p99 above 3.1s"
     * are the same alert. Deliberately simple: anything smarter (similar incidents across services)
     * is a retrieval problem, and it comes with the vector store.
     */
    static String fingerprint(Alert alert) {
        return alert.service().toLowerCase(Locale.ROOT) + "|"
                + NUMBER.matcher(alert.title().toLowerCase(Locale.ROOT).trim()).replaceAll("#");
    }

    @PreDestroy
    void close() {
        settler.shutdownNow();
    }
}
