package io.github.javatoailab.incidentpilot.runbooks;

/**
 * The unit that gets indexed and returned. Choosing it is like choosing what a database index points
 * at: a whole runbook, or one section of it. Search can only ever return one of these.
 *
 * @param id      {@code runbookId} or {@code runbookId#section-slug}
 * @param heading the section heading, or {@code null} for a whole runbook
 * @param text    what gets embedded and keyword-indexed
 */
public record Chunk(String id, String runbookId, String title, String heading, String text) {
}
