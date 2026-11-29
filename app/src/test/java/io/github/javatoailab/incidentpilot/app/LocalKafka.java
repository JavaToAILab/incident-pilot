package io.github.javatoailab.incidentpilot.app;

import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

/**
 * A Kafka broker on localhost:9092 inside a JVM, for running IncidentPilot without Docker. The same
 * broker code as a real one; it just keeps its data in a temporary directory and forgets it on exit.
 *
 * <pre>
 * mvn -q -pl app exec:java -Dexec.mainClass=io.github.javatoailab.incidentpilot.app.LocalKafka
 * </pre>
 */
public final class LocalKafka {

    public static void main(String[] args) throws Exception {
        EmbeddedKafkaKraftBroker broker = new EmbeddedKafkaKraftBroker(1, 3).kafkaPorts(9092);
        broker.afterPropertiesSet();
        Runtime.getRuntime().addShutdownHook(new Thread(broker::destroy));
        System.out.println("Kafka is running on " + broker.getBrokersAsString() + " (Ctrl+C to stop)");
        Thread.currentThread().join();
    }
}
