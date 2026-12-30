package io.github.watchmanla.engine;

import io.github.watchmanla.parse.LineFormat;
import io.github.watchmanla.parse.TextPattern;
import java.util.ArrayList;
import java.util.List;

/** What to look for. Stored as JSON; {@link #validated()} fills defaults and explains mistakes. */
public record Watch(Type type, String pattern, String groupBy, String start, List<String> steps, String end,
                    Long withinMs, String message, Severity severity) {
    public enum Type { MATCH, SEQUENCE }
    public enum Severity { INFO, WARNING, CRITICAL }

    public Watch validated() {
        if (type == null) throw new IllegalArgumentException("Choose a watch type");
        Severity sev = severity == null ? Severity.WARNING : severity;
        String msg = message == null || message.isBlank() ? null : message.strip();
        if (type == Type.MATCH) {
            TextPattern.of(pattern);
            return new Watch(type, pattern.strip(), null, null, List.of(), null, null, msg, sev);
        }
        String key = groupBy == null || groupBy.isBlank() ? "thread" : groupBy.strip().replaceAll("[{}]", "");
        var middle = steps == null ? List.<String>of() : steps.stream().filter(s -> s != null && !s.isBlank()).map(String::strip).toList();
        String last = end == null || end.isBlank() ? null : end.strip();
        if (start == null || start.isBlank()) throw new IllegalArgumentException("Add the message that starts the flow");
        if (middle.isEmpty() && last == null) throw new IllegalArgumentException("Add at least one step or an end message");
        if (withinMs == null || withinMs < 1) throw new IllegalArgumentException("Set how long the flow may take");
        TextPattern.of(start);
        middle.forEach(TextPattern::of);
        if (last != null) TextPattern.of(last);
        return new Watch(type, null, key, start.strip(), middle, last, withinMs, msg, sev);
    }

    /** Rejects a group-by field that could never have a value, since such a watch would silently find nothing. */
    public void checkGrouping(LineFormat format) {
        if (type != Type.SEQUENCE || format.names().contains(groupBy)) return;
        var patterns = new ArrayList<>(List.of(start));
        patterns.addAll(expected());
        for (String p : patterns)
            if (!TextPattern.of(p).captures(groupBy))
                throw new IllegalArgumentException("Can't group by " + groupBy + ": the source's log format has no {" + groupBy
                        + "}, and '" + p + "' doesn't capture it");
    }

    /** Everything that should follow the start, in order. */
    public List<String> expected() {
        var all = new ArrayList<>(steps);
        if (end != null) all.add(end);
        return all;
    }

    /** Whether two definitions would find the same things; message and severity only affect wording. */
    public boolean sameRules(Watch o) {
        return new Watch(type, pattern, groupBy, start, steps, end, withinMs, null, null)
                .equals(new Watch(o.type, o.pattern, o.groupBy, o.start, o.steps, o.end, o.withinMs, null, null));
    }
}
