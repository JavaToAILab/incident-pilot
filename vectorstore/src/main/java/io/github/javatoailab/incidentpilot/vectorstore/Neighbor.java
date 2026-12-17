package io.github.javatoailab.incidentpilot.vectorstore;

/** One search result: a row id and its cosine similarity to the query (1 = same direction). */
public record Neighbor(String id, double score) {
}
