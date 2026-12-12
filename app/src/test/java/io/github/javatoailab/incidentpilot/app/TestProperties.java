package io.github.javatoailab.incidentpilot.app;

import java.time.Duration;

/** PilotProperties for unit tests, without starting Spring. */
final class TestProperties {

    private TestProperties() {
    }

    static PilotProperties with(int maxLines, Duration maxAge, boolean coalesce, Duration window, Duration settle,
                                int maxConcurrent, int queueCapacity) {
        return new PilotProperties(
                new PilotProperties.Topics("incident.alerts", "incident.logs", 3),
                new PilotProperties.Logs(maxLines, maxAge),
                new PilotProperties.Coalesce(coalesce, window, settle),
                new PilotProperties.Summaries(maxConcurrent, queueCapacity, "incident-summary", true),
                new PilotProperties.Model(8192, 1024),
                new PilotProperties.Runbooks(false, RunbookSearch.Mode.KEYWORD, "", "", "", 16));
    }

    static PilotProperties defaults() {
        return with(2000, Duration.ofMinutes(15), true, Duration.ofMinutes(10), Duration.ZERO, 2, 20);
    }
}
