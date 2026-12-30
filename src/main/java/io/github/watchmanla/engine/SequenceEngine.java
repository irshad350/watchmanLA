package io.github.watchmanla.engine;

import io.github.watchmanla.parse.LogEvent;
import io.github.watchmanla.parse.TextPattern;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Follows flows such as one API call through its log lines and reports those that stop part way.
 *
 * <p>Deadlines use the logs' own clock, so replaying last week's file gives the same answer as watching it
 * live. The wall clock is only used when logs have gone quiet.
 */
final class SequenceEngine implements Engine {
    private static final int MAX_LINES = 200, MAX_LINE = 4 * 1024;
    /** Allows for polling and for entries held back while their stack trace arrives. */
    private static final long GRACE_MS = 3_000;
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z][a-zA-Z0-9]*)}");

    private final String name;
    private final Watch watch;
    private final TextPattern start;
    private final List<String> labels;
    private final List<TextPattern> expected;
    private final Map<String, OpenFlow> open;
    private final Map<String, Long> clock = new HashMap<>();
    private Results results = new Results();

    SequenceEngine(String name, Watch watch, Map<String, OpenFlow> open) {
        this.name = name;
        this.watch = watch;
        this.start = TextPattern.of(watch.start());
        this.labels = watch.expected();
        this.expected = labels.stream().map(TextPattern::of).toList();
        this.open = new LinkedHashMap<>(open);
    }

    /** Thread names repeat across processes, so they only identify a flow within one. Other ids are global. */
    private String id(LogEvent e, String key) {
        return watch.groupBy().equals("thread") ? e.instance() + '\n' + key : key;
    }

    @Override public void accept(LogEvent e) {
        clock.merge(e.instance(), e.at(), Math::max);

        var captured = start.match(e.text());
        if (captured != null) { begin(e, captured); return; }

        String lineKey = value(e, Map.of());
        if (lineKey != null) {
            // Every line carries the key (a thread, say), so all of them belong to its flow.
            String id = id(e, lineKey);
            OpenFlow flow = current(id, e);
            if (flow == null) return;
            addLine(flow, e);
            for (int i = flow.next; i < expected.size(); i++) {
                var c = expected.get(i).match(e.text());
                if (c != null) { reach(id, flow, i, e, c); break; }
            }
            return;
        }
        // The key is only in the messages themselves, so a line has to match before we know its flow.
        for (int i = 0; i < expected.size(); i++) {
            var c = expected.get(i).match(e.text());
            if (c == null) continue;
            String key = value(e, c);
            if (key == null) { results.withoutKey++; continue; }
            OpenFlow flow = current(id(e, key), e);
            if (flow == null) return;
            if (i < flow.next) continue;
            addLine(flow, e);
            reach(id(e, key), flow, i, e, c);
            return;
        }
    }

    private void begin(LogEvent e, Map<String, String> captured) {
        String key = value(e, captured);
        if (key == null) { results.withoutKey++; return; }
        String id = id(e, key);
        OpenFlow previous = current(id, e);
        if (previous != null) close(id, previous, Flow.Reason.RESTARTED);

        var f = new OpenFlow();
        f.instance = e.instance();
        f.key = key;
        f.startedAt = f.lastAt = e.at();
        f.seenAt = System.currentTimeMillis();
        f.steps.add(new Flow.Step(0, e.at()));
        e.fields().forEach((k, v) -> { if (!k.equals("message") && !k.equals("timestamp")) f.fields.put(k, v); });
        f.fields.putAll(captured);
        addLine(f, e);
        open.put(id, f);
        results.open.put(id, f);
    }

    /** The open flow for an id, unless this event shows its time had already run out. */
    private OpenFlow current(String id, LogEvent e) {
        OpenFlow flow = open.get(id);
        if (flow == null || e.at() <= flow.startedAt + watch.withinMs()) return flow;
        close(id, flow, Flow.Reason.TIMEOUT);
        return null;
    }

    private void reach(String id, OpenFlow flow, int step, LogEvent e, Map<String, String> captured) {
        flow.steps.add(new Flow.Step(step + 1, e.at()));
        flow.next = step + 1;
        flow.lastAt = e.at();
        captured.forEach(flow.fields::putIfAbsent);
        if (flow.next == expected.size())
            close(id, flow, flow.steps.size() == expected.size() + 1 ? null : Flow.Reason.SKIPPED);
    }

    private void close(String id, OpenFlow f, Flow.Reason reason) {
        open.remove(id);
        results.open.put(id, null);
        var seen = new HashSet<Integer>();
        f.steps.forEach(s -> seen.add(s.index()));
        String missing = null;
        for (int i = 1; i <= expected.size() && missing == null; i++) if (!seen.contains(i)) missing = labels.get(i - 1);
        int lastIndex = f.steps.getLast().index();
        String last = lastIndex == 0 ? watch.start() : labels.get(lastIndex - 1);
        boolean ended = f.next == expected.size();
        results.flows.add(new Flow(f.instance, f.key,
                reason == null ? Flow.Status.COMPLETED : Flow.Status.INCOMPLETE, reason, f.startedAt,
                ended ? Math.max(0, f.lastAt - f.startedAt) : null, last, missing,
                reason == null ? null : message(f, reason, last, missing),
                List.copyOf(f.steps), Map.copyOf(f.fields), List.copyOf(f.lines), f.droppedLines));
    }

    private String message(OpenFlow f, Flow.Reason reason, String last, String missing) {
        String template = watch.message() != null ? watch.message()
                : reason == Flow.Reason.SKIPPED ? "Finished without '{missingStep}'"
                : "Stopped after '{lastStep}', expected '{missingStep}'";
        var values = new HashMap<>(f.fields);
        values.put("watch", name);
        values.put("lastStep", last);
        values.put("missingStep", missing);
        values.put(watch.groupBy(), f.key);
        return PLACEHOLDER.matcher(template)
                .replaceAll(m -> Matcher.quoteReplacement(values.getOrDefault(m.group(1), m.group())));
    }

    private void addLine(OpenFlow f, LogEvent e) {
        if (f.lines.size() >= MAX_LINES) f.droppedLines++;
        else f.lines.add(e.raw().length() > MAX_LINE ? e.raw().substring(0, MAX_LINE) + "…" : e.raw());
        results.open.put(id(e, f.key), f);
    }

    private String value(LogEvent e, Map<String, String> captured) {
        String v = captured.get(watch.groupBy());
        if (v == null) v = e.fields().get(watch.groupBy());
        return v == null || v.isBlank() ? null : v;
    }

    @Override public void tick(long now, boolean caughtUp) {
        for (var entry : List.copyOf(open.entrySet())) {
            OpenFlow f = entry.getValue();
            boolean logsMovedOn = clock.getOrDefault(f.instance, Long.MIN_VALUE) > f.startedAt + watch.withinMs();
            boolean quiet = caughtUp && now > f.seenAt + watch.withinMs() + GRACE_MS;
            if (logsMovedOn || quiet) close(entry.getKey(), f, Flow.Reason.TIMEOUT);
        }
    }

    @Override public int openCount() { return open.size(); }

    @Override public Results drain() {
        Results r = results;
        results = new Results();
        return r;
    }
}
