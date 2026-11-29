package io.github.javatoailab.incidentpilot.app;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.javatoailab.incidentpilot.context.Alert;

import java.time.Instant;
import java.time.format.DateTimeParseException;

/**
 * Reads an alert from a Kafka message. The format is deliberately small:
 *
 * <pre>{"service":"payment-service","title":"p99 latency above 2s for 5 minutes",
 *  "description":"POST /v2/payments p99 2.8s, error rate 4.1%","fired_at":"2026-11-03T02:13:00Z"}</pre>
 *
 * <p>Anything else is rejected here, at the edge, with a message that says what was wrong. A message
 * that can never be parsed is a poison message: retrying it only blocks the partition behind it, so
 * the listener's error handler sends it straight to the dead-letter topic instead.
 */
final class AlertMessage {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Alerts are a few hundred bytes; anything this large is a mistake or an attack, not an alert. */
    static final int MAX_BYTES = 16 * 1024;

    private AlertMessage() {
    }

    static Alert parse(String value) {
        if (value == null || value.isBlank()) {
            throw new InvalidMessageException("empty alert message");
        }
        if (value.length() > MAX_BYTES) {
            throw new InvalidMessageException("alert message is " + value.length() + " characters; the limit is " + MAX_BYTES);
        }
        JsonNode node;
        try {
            node = JSON.readTree(value);
        } catch (JsonProcessingException e) {
            throw new InvalidMessageException("alert message is not JSON");
        }
        if (node == null || !node.isObject()) {
            throw new InvalidMessageException("alert message must be a JSON object");
        }
        String service = text(node, "service", true);
        String title = text(node, "title", true);
        String description = text(node, "description", false);
        String firedAt = text(node, "fired_at", true);
        Instant fired;
        try {
            fired = Instant.parse(firedAt);
        } catch (DateTimeParseException e) {
            throw new InvalidMessageException("fired_at must be an ISO-8601 instant, such as 2026-11-03T02:13:00Z");
        }
        return new Alert(service, title, description, fired);
    }

    private static String text(JsonNode node, String field, boolean required) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            if (required) {
                throw new InvalidMessageException("alert message has no " + field);
            }
            return null;
        }
        if (!value.isTextual() || (required && value.asText().isBlank())) {
            throw new InvalidMessageException(field + " must be a non-empty string");
        }
        return value.asText();
    }
}
