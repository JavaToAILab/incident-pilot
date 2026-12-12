package io.github.javatoailab.incidentpilot.runbooks;

/** One search result. Scores are only comparable within one search method. */
public record Hit(Chunk chunk, double score) {
}
