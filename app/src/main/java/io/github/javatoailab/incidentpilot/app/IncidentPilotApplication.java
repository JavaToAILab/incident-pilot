package io.github.javatoailab.incidentpilot.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * IncidentPilot as a running application: alerts and log lines arrive on Kafka, each new incident is
 * summarized by the pipeline from Articles 5 to 7, and every change is pushed to browsers over
 * server-sent events.
 *
 * <pre>
 *   incident.logs   ──▶ LogListener   ──▶ LogWindow (recent lines per service)
 *   incident.alerts ──▶ AlertListener ──▶ IncidentTracker ──▶ SummaryWorker ──▶ IncidentSummarizer
 *                                              │                    │
 *                                              └──────▶ IncidentEvents ◀──┘ ──▶ GET /incidents/stream (SSE)
 * </pre>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class IncidentPilotApplication {

    public static void main(String[] args) {
        SpringApplication.run(IncidentPilotApplication.class, args);
    }
}
