package io.github.javatoailab.incidentpilot.runbooks;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** How runbooks are cut into chunks before indexing. */
public enum Chunking {

    /** One chunk per runbook: the whole document. */
    WHOLE_RUNBOOK,

    /**
     * One chunk per {@code ##} section. Each chunk starts with the runbook's title and the section's
     * heading, because "Mitigate" on its own says nothing about which problem it mitigates.
     */
    SECTION;

    public List<Chunk> split(List<Runbook> runbooks) {
        List<Chunk> chunks = new ArrayList<>();
        for (Runbook runbook : runbooks) {
            if (this == WHOLE_RUNBOOK) {
                chunks.add(new Chunk(runbook.id(), runbook.id(), runbook.title(), null, runbook.fullText()));
                continue;
            }
            for (Runbook.Section section : runbook.sections()) {
                String text = runbook.title() + " - " + section.heading() + "\n" + section.text();
                chunks.add(new Chunk(runbook.id() + "#" + slug(section.heading()), runbook.id(), runbook.title(),
                        section.heading(), text));
            }
        }
        return List.copyOf(chunks);
    }

    static String slug(String heading) {
        return heading.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
    }
}
