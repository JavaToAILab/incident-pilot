package io.github.javatoailab.incidentpilot.runbooks;

import java.util.List;
import java.util.Objects;

/**
 * A runbook: what an on-call engineer reads when an alert fires. Written in Markdown, one file per
 * problem, with a {@code # Title}, a {@code services:} line and {@code ## Section} headings.
 *
 * @param id       the file name without {@code .md}; stable, used in citations
 * @param services which services the runbook applies to, as written in the file
 */
public record Runbook(String id, String title, String services, List<Section> sections) {

    public record Section(String heading, String text) {
        public Section {
            Objects.requireNonNull(heading);
            Objects.requireNonNull(text);
        }
    }

    public Runbook {
        Objects.requireNonNull(id);
        Objects.requireNonNull(title);
        services = services == null ? "" : services;
        sections = List.copyOf(sections);
    }

    /** The whole runbook as one piece of text, the way a person would read it. */
    public String fullText() {
        StringBuilder text = new StringBuilder(title).append('\n');
        if (!services.isEmpty()) {
            text.append("services: ").append(services).append('\n');
        }
        for (Section section : sections) {
            text.append('\n').append(section.heading()).append('\n').append(section.text()).append('\n');
        }
        return text.toString();
    }
}
