package io.github.javatoailab.incidentpilot.app;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * The way out. {@code GET /incidents} for a plain snapshot, {@code GET /incidents/stream} for a live
 * stream that a browser's {@code EventSource} can read with no library at all.
 */
@RestController
@RequestMapping("/incidents")
public class IncidentController {

    private final IncidentTracker tracker;
    private final IncidentEvents events;

    public IncidentController(IncidentTracker tracker, IncidentEvents events) {
        this.tracker = tracker;
        this.events = events;
    }

    @GetMapping
    public List<IncidentView> incidents() {
        return tracker.views();
    }

    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        return events.subscribe(tracker::views);
    }
}
