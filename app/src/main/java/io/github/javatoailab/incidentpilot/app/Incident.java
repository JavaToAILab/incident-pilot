package io.github.javatoailab.incidentpilot.app;

import io.github.javatoailab.incidentpilot.context.Alert;
import io.github.javatoailab.incidentpilot.structured.IncidentSummary;
import io.github.javatoailab.incidentpilot.structured.SummaryOutcome;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * One incident: the first alert that opened it, how many repeats have joined it since, and where its
 * summary has got to. Changed by the Kafka listener thread (repeats) and a summary worker thread
 * (status), so every method is synchronized and {@link #view()} hands out an immutable copy.
 */
final class Incident {

    enum Status {
        /** Waiting a few seconds for repeats and late log lines before it is summarized. */
        SETTLING,
        /** Waiting for a free model-call slot. */
        QUEUED,
        SUMMARIZING,
        SUMMARIZED,
        /** The model answered, but even after one repair the answer broke the contract. */
        REJECTED,
        /** The model could not be reached. */
        UNAVAILABLE,
        /** No summary was attempted, because the model-call queue was full. */
        SKIPPED
    }

    private final String id;
    private final String fingerprint;
    private final Alert alert;
    private final Instant openedAt;
    private Instant lastAlertAt;
    private int alertCount = 1;
    private Status status = Status.SETTLING;
    private Integer logLines;
    private Instant summaryStartedAt;
    private Instant finishedAt;
    private Integer modelCalls;
    private IncidentSummary summary;
    private List<String> problems = List.of();
    private String reason;

    Incident(String id, String fingerprint, Alert alert, Instant openedAt) {
        this.id = id;
        this.fingerprint = fingerprint;
        this.alert = alert;
        this.openedAt = openedAt;
        this.lastAlertAt = openedAt;
    }

    String id() {
        return id;
    }

    String fingerprint() {
        return fingerprint;
    }

    Alert alert() {
        return alert;
    }

    synchronized Instant lastAlertAt() {
        return lastAlertAt;
    }

    synchronized void repeat(Instant at) {
        alertCount++;
        lastAlertAt = at;
    }

    synchronized Status status() {
        return status;
    }

    synchronized void queued() {
        status = Status.QUEUED;
    }

    synchronized void started(int lines, Instant at) {
        status = Status.SUMMARIZING;
        logLines = lines;
        summaryStartedAt = at;
    }

    synchronized void skipped(String why, Instant at) {
        status = Status.SKIPPED;
        reason = why;
        finishedAt = at;
    }

    synchronized void finished(SummaryOutcome outcome, Instant at) {
        finishedAt = at;
        modelCalls = outcome.modelCalls();
        switch (outcome) {
            case SummaryOutcome.Accepted a -> {
                status = Status.SUMMARIZED;
                summary = a.summary();
                problems = a.fixedViolations();
            }
            case SummaryOutcome.Rejected r -> {
                status = Status.REJECTED;
                // The violations, not the reply: the reply can quote customer data from the logs.
                List<String> all = new ArrayList<>(r.firstViolations());
                all.addAll(r.violations());
                problems = List.copyOf(all);
            }
            case SummaryOutcome.Unavailable u -> {
                status = Status.UNAVAILABLE;
                reason = u.reason();
            }
        }
    }

    synchronized IncidentView view() {
        return new IncidentView(id, alert.service(), alert.title(), status.name(), alertCount, openedAt, lastAlertAt,
                logLines,
                summaryStartedAt == null ? null : Duration.between(openedAt, summaryStartedAt).toMillis(),
                finishedAt == null ? null : Duration.between(openedAt, finishedAt).toMillis(),
                modelCalls, summary, problems, reason);
    }
}
