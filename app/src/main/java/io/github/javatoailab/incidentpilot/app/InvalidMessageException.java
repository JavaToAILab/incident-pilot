package io.github.javatoailab.incidentpilot.app;

/** A Kafka message that will never be valid, however often it is retried. Goes to the dead-letter topic. */
public class InvalidMessageException extends RuntimeException {

    public InvalidMessageException(String message) {
        super(message);
    }
}
