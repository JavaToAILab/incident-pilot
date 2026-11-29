package io.github.javatoailab.incidentpilot.app;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * The two ways in. Both listeners return in microseconds: they parse, hand off and go back to Kafka
 * for the next record. Nothing here waits for a model.
 *
 * <p>That matters more than it looks. A Kafka consumer that doesn't poll within
 * {@code max.poll.interval.ms} (five minutes by default) is assumed dead; the group rebalances and its
 * partitions, and the records it was still working on, go to another consumer. A summary that takes
 * 10 seconds, times a few hundred alerts in one poll, is well past that.
 */
@Component
public class KafkaListeners {

    private final IncidentTracker tracker;
    private final LogWindow logs;

    public KafkaListeners(IncidentTracker tracker, LogWindow logs) {
        this.tracker = tracker;
        this.logs = logs;
    }

    @KafkaListener(id = "alerts", topics = "${incident-pilot.topics.alerts}", groupId = "incident-pilot-alerts")
    public void onAlert(ConsumerRecord<String, String> record) {
        tracker.onAlert(AlertMessage.parse(record.value()));
    }

    /** Log lines are keyed by service name; the value is the raw line, as a log shipper would send it. */
    @KafkaListener(id = "logs", topics = "${incident-pilot.topics.logs}", groupId = "incident-pilot-logs")
    public void onLog(ConsumerRecord<String, String> record) {
        if (record.key() == null || record.key().isBlank()) {
            throw new InvalidMessageException("log message has no key; the key must be the service name");
        }
        if (record.value() != null && !record.value().isBlank()) {
            logs.append(record.key(), record.value());
        }
    }
}
