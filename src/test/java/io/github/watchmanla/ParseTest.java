package io.github.watchmanla;

import static org.junit.jupiter.api.Assertions.*;

import io.github.watchmanla.parse.*;
import java.time.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ParseTest {
    static final long NOW = System.currentTimeMillis();

    static LogEvent parse(String format, String line) { return LineFormat.of(format).parse(line, "a", NOW); }

    @Test void readsThreadNamesContainingDashes() {
        var e = parse("{timestamp} - {thread} - {class} - {message}",
                "2026-12-30 10:00:00,123 - http-nio-8080-exec-5 - com.acme.Orders - Order validated - id=7");
        assertEquals("http-nio-8080-exec-5", e.fields().get("thread"));
        assertEquals("com.acme.Orders", e.fields().get("class"));
        assertEquals("Order validated - id=7", e.text());
        assertEquals(LocalDateTime.of(2026, 12, 30, 10, 0, 0, 123_000_000).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), e.at());
    }

    @Test void readsSpringBootPadding() {
        String line = "2026-12-30T10:00:00.123+05:30  INFO 4242 --- [shop] [           main] c.a.Orders                  : Started";
        String f = LineFormat.suggest(List.of(line));
        var e = parse(f, line);
        assertEquals("main", e.fields().get("thread"));
        assertEquals("INFO", e.fields().get("level"));
        assertEquals(Instant.parse("2026-12-30T04:30:00.123Z").toEpochMilli(), e.at());
    }

    @ParameterizedTest @ValueSource(strings = {
            "2026-12-30 10:00:00", "2026-12-30 10:00:00.123", "2026-12-30T10:00:00Z", "2026-12-30T10:00:00.123456+0530",
            "2026/12/30 10:00:00", "30-Dec-2026 10:00:00.123", "30/Dec/2026:10:00:00 +0530", "10:00:00.123", "1798624800123", "1798624800"})
    void readsTimestamp(String ts) {
        var e = parse("{timestamp} {message}", ts + " hello there");
        assertNotNull(e);
        assertEquals("hello there", e.text());
    }

    @Test void rejectsUnusableFormats() {
        assertThrows(IllegalArgumentException.class, () -> LineFormat.of("{timestamp} {thread}"));
        assertThrows(IllegalArgumentException.class, () -> LineFormat.of("{thread}{message}"));
        assertThrows(IllegalArgumentException.class, () -> LineFormat.of("{a} {a} {message}"));
    }

    @Test void plainPatternsAreLiteralAndCapture() {
        var p = TextPattern.of("paid (id={orderId}) $");
        assertEquals(Map.of("orderId", "A-17"), p.match("was paid (id=A-17) $5"));
        assertNull(p.match("paid id=A-17"));
        assertEquals(Map.of("ms", "42"), TextPattern.of("regex: took (?<ms>\\d+)ms").match("took 42ms"));
        assertThrows(IllegalArgumentException.class, () -> TextPattern.of("regex:("));
    }
}
