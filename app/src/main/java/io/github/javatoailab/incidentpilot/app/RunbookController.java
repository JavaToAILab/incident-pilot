package io.github.javatoailab.incidentpilot.app;

import io.github.javatoailab.incidentpilot.runbooks.Hit;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;


import java.util.Map;

/** {@code GET /runbooks/search?q=...}: the runbooks most relevant to a description of a problem. */
@RestController
public class RunbookController {

    /** A result as the dashboard shows it: which runbook, which section, and the section's text. */
    public record Result(String runbookId, String title, String section, double score, String text) {
        static Result of(Hit hit) {
            return new Result(hit.chunk().runbookId(), hit.chunk().title(), hit.chunk().heading(),
                    Math.round(hit.score() * 10_000) / 10_000.0, hit.chunk().text());
        }
    }

    private final RunbookSearch search;

    public RunbookController(RunbookSearch search) {
        this.search = search;
    }

    @GetMapping("/runbooks/search")
    public ResponseEntity<?> search(@RequestParam("q") String query, @RequestParam(name = "k", defaultValue = "3") int k) {
        if (query.isBlank() || query.length() > 4000) {
            return ResponseEntity.badRequest().body(Map.of("error", "q must be 1 to 4000 characters"));
        }
        int limit = Math.min(Math.max(k, 1), 10);
        return search.search(query, limit)
                .<ResponseEntity<?>>map(hits -> ResponseEntity.ok(hits.stream().map(Result::of).toList()))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body(Map.of("state", search.state().name().toLowerCase(), "detail", search.detail())));
    }
}
