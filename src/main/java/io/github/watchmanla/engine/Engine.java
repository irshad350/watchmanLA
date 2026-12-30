package io.github.watchmanla.engine;

import io.github.watchmanla.parse.LogEvent;
import io.github.watchmanla.parse.TextPattern;
import java.util.Map;

public interface Engine {
    void accept(LogEvent event);

    /** @param caughtUp nothing is waiting to be read, so silence really means a log line is missing */
    default void tick(long now, boolean caughtUp) {}

    default int openCount() { return 0; }

    /** Returns results gathered so far and starts afresh. */
    Results drain();

    static Engine of(String name, Watch watch, Map<String, OpenFlow> open) {
        return watch.type() == Watch.Type.SEQUENCE ? new SequenceEngine(name, watch, open) : new MatchEngine(watch);
    }

    final class MatchEngine implements Engine {
        private static final int MAX_LINE = 8 * 1024;
        private final TextPattern pattern;
        private Results results = new Results();

        MatchEngine(Watch w) { pattern = TextPattern.of(w.pattern()); }

        @Override public void accept(LogEvent e) {
            var captured = pattern.match(e.text());
            if (captured == null) return;
            var fields = new java.util.LinkedHashMap<>(captured);
            e.fields().forEach((k, v) -> { if (!k.equals("message") && !k.equals("timestamp")) fields.putIfAbsent(k, v); });
            String raw = e.raw().length() > MAX_LINE ? e.raw().substring(0, MAX_LINE) + "…" : e.raw();
            results.matches.add(new Match(e.instance(), e.at(), fields, raw));
        }

        @Override public Results drain() {
            Results r = results;
            results = new Results();
            return r;
        }
    }
}
