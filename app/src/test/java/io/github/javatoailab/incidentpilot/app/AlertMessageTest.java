package io.github.javatoailab.incidentpilot.app;

import io.github.javatoailab.incidentpilot.context.Alert;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AlertMessageTest {

    @Test
    void readsAWellFormedAlert() {
        Alert alert = AlertMessage.parse("{\"service\":\"payment-service\",\"title\":\"p99 latency above 2s\","
                + "\"description\":\"p99 2.8s\",\"fired_at\":\"2026-11-03T02:13:00Z\",\"labels\":{\"team\":\"payments\"}}");
        assertEquals("payment-service", alert.service());
        assertEquals("p99 latency above 2s", alert.title());
        assertEquals("p99 2.8s", alert.description());
        assertEquals(Instant.parse("2026-11-03T02:13:00Z"), alert.firedAt());
    }

    @Test
    void saysExactlyWhatIsWrongWithABadOne() {
        assertEquals("alert message is not JSON", message("{\"service\":"));
        assertEquals("alert message must be a JSON object", message("[1,2]"));
        assertEquals("alert message has no title", message("{\"service\":\"a\",\"fired_at\":\"2026-11-03T02:13:00Z\"}"));
        assertEquals("service must be a non-empty string", message("{\"service\":42,\"title\":\"t\",\"fired_at\":\"2026-11-03T02:13:00Z\"}"));
        assertEquals("fired_at must be an ISO-8601 instant, such as 2026-11-03T02:13:00Z",
                message("{\"service\":\"a\",\"title\":\"t\",\"fired_at\":\"yesterday\"}"));
        assertEquals("empty alert message", message(" "));
    }

    @Test
    void refusesAnOversizedMessageBeforeParsingIt() {
        String huge = "{\"service\":\"a\",\"title\":\"" + "x".repeat(AlertMessage.MAX_BYTES) + "\"}";
        assertEquals(true, message(huge).startsWith("alert message is "));
    }

    private static String message(String json) {
        return assertThrows(InvalidMessageException.class, () -> AlertMessage.parse(json)).getMessage();
    }
}
