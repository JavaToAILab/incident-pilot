package io.github.javatoailab.incidentpilot.runbooks;

/** A saved index that can't be used with the current embedder or runbooks. Rebuild it. */
public class IndexMismatchException extends RuntimeException {

    public IndexMismatchException(String message) {
        super(message);
    }
}
