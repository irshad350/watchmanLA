package io.github.watchmanla.parse;

import java.time.ZoneId;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A log layout written as text with placeholders, for example
 * {@code {timestamp} - {thread} - {class} - {message}}. A blank layout treats each line as one message.
 */
public final class LineFormat {
    /** Layouts tried, in order, when suggesting one for a file. */
    public static final Map<String, String> PRESETS;
    static {
        var p = new LinkedHashMap<String, String>();
        p.put("Spring Boot", "{timestamp} {level} {pid} --- [{app}] [{thread}] {class} : {message}");
        p.put("Spring Boot (no app name)", "{timestamp} {level} {pid} --- [{thread}] {class} : {message}");
        p.put("Logback default", "{timestamp} [{thread}] {level} {class} - {message}");
        p.put("Log4j common", "{timestamp} {level} [{thread}] {class} - {message}");
        p.put("Tomcat", "{timestamp} {level} [{thread}] {class} {message}");
        p.put("Dashes with level", "{timestamp} - {thread} - {level} - {class} - {message}");
        p.put("Dashes", "{timestamp} - {thread} - {class} - {message}");
        p.put("Timestamp and message", "{timestamp} {message}");
        PRESETS = Collections.unmodifiableMap(p);
    }

    static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z][a-zA-Z0-9]*)}");

    private final Pattern regex;
    private final List<String> names;
    private final ZoneId zone;

    private LineFormat(Pattern regex, List<String> names, ZoneId zone) {
        this.regex = regex;
        this.names = names;
        this.zone = zone;
    }

    public static LineFormat of(String format) {
        if (format == null || format.isBlank()) return new LineFormat(null, List.of(), ZoneId.systemDefault());
        String f = format.strip();
        var names = new ArrayList<String>();
        var re = new StringBuilder("^\\s*");
        Matcher m = PLACEHOLDER.matcher(f);
        int at = 0;
        while (m.find()) {
            String name = m.group(1);
            if (names.contains(name)) throw new IllegalArgumentException("{" + name + "} is used twice in the log format");
            if (at > 0 && m.start() == at)
                throw new IllegalArgumentException("Put some text or a space between {" + names.getLast() + "} and {" + name + "}");
            re.append(literal(f.substring(at, m.start())));
            names.add(name);
            re.append("(?<").append(name).append('>').append(switch (name) {
                case "timestamp" -> Timestamps.REGEX;
                case "level" -> "\\s*[A-Za-z]+\\s*?";
                case "class", "pid" -> "\\S+";
                default -> ".*?";
            }).append(')');
            at = m.end();
        }
        if (!names.contains("message")) throw new IllegalArgumentException("The log format needs a {message} placeholder");
        re.append(literal(f.substring(at))).append("$");
        return new LineFormat(Pattern.compile(re.toString()), List.copyOf(names), ZoneId.systemDefault());
    }

    private static String literal(String s) {
        var out = new StringBuilder();
        Matcher m = Pattern.compile("\\s+|\\S+").matcher(s);
        while (m.find()) out.append(m.group().isBlank() ? "\\s+" : Pattern.quote(m.group()));
        return out.toString();
    }

    public List<String> names() { return names; }

    public boolean multiLine() { return regex != null; }

    /** Parses the first line of an entry, or returns null when the line doesn't fit the layout. */
    public LogEvent parse(String line, String instance, long now) {
        if (regex == null) return new LogEvent(now, instance, line, line, Map.of("message", line));
        Matcher m = regex.matcher(line);
        if (!m.find()) return null;
        var fields = new LinkedHashMap<String, String>();
        for (String n : names) fields.put(n, m.group(n).strip());
        long at = now;
        if (fields.containsKey("timestamp")) {
            OptionalLong t = Timestamps.parse(fields.get("timestamp"), zone, now);
            if (t.isEmpty()) return null;
            at = t.getAsLong();
        }
        return new LogEvent(at, instance, fields.get("message"), line, fields);
    }

    /** The preset that fits the most sample lines, or null when none fits any. */
    public static String suggest(List<String> lines) {
        String best = null;
        long bestCount = 0;
        for (String preset : PRESETS.values()) {
            LineFormat f = of(preset);
            long n = lines.stream().filter(l -> f.parse(l, "", System.currentTimeMillis()) != null).count();
            if (n > bestCount) { best = preset; bestCount = n; }
        }
        return best;
    }
}
