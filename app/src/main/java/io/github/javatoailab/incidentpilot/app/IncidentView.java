package io.github.javatoailab.incidentpilot.app;

import io.github.javatoailab.incidentpilot.structured.IncidentSummary;

import java.time.Instant;
import java.util.List;

/**
 * What the dashboard sees of an incident: an immutable snapshot, sent as the data of every event.
 *
 * @param waitedMillis   from the first alert until the model call started (settling plus queueing)
 * @param finishedMillis from the first alert until the summary was accepted, rejected or given up on
 * @param summary        present only once it has passed every check; nothing unvalidated is ever sent
 * @param problems       contract violations: fixed by a repair, or the reason for a rejection
 * @param reason         why there is no summary, when the model was unavailable or the queue was full
 */
public record IncidentView(
        String id,
        String service,
        String title,
        String status,
        int alertCount,
        Instant openedAt,
        Instant lastAlertAt,
        Integer logLines,
        Long waitedMillis,
        Long finishedMillis,
        Integer modelCalls,
        IncidentSummary summary,
        List<String> problems,
        String reason) {
}
