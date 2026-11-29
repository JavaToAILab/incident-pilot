package io.github.javatoailab.incidentpilot.app;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LogWindowTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-03T02:00:00Z"));

    @Test
    void keepsOnlyTheNewestLinesPerService() {
        LogWindow window = new LogWindow(TestProperties.with(3, Duration.ofMinutes(15), true,
                Duration.ofMinutes(10), Duration.ZERO, 1, 1), clock);
        for (int i = 1; i <= 5; i++) {
            window.append("payment-service", "line " + i);
        }
        window.append("checkout-service", "other");

        assertEquals(List.of("line 3", "line 4", "line 5"), window.snapshot("payment-service"));
        assertEquals(List.of("other"), window.snapshot("checkout-service"));
        assertEquals(List.of(), window.snapshot("unknown-service"));
    }

    @Test
    void dropsLinesOlderThanTheWindow() {
        LogWindow window = new LogWindow(TestProperties.with(100, Duration.ofMinutes(15), true,
                Duration.ofMinutes(10), Duration.ZERO, 1, 1), clock);
        window.append("payment-service", "old");
        clock.advance(Duration.ofMinutes(10));
        window.append("payment-service", "recent");
        clock.advance(Duration.ofMinutes(6));

        assertEquals(List.of("recent"), window.snapshot("payment-service"));
    }
}
