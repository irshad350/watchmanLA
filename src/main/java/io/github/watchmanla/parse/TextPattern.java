package io.github.watchmanla.parse;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * What a user types to find a message. Plain text matches anywhere in the message, {@code {name}} captures
 * a value, and a {@code regex:} prefix switches to a regular expression with {@code (?<name>...)} groups.
 */
public final class TextPattern {
    public static final String REGEX_PREFIX = "regex:";
    private final Pattern regex;

    private TextPattern(Pattern regex) { this.regex = regex; }

    public static TextPattern of(String spec) {
        if (spec == null || spec.isBlank()) throw new IllegalArgumentException("A pattern can't be empty");
        String s = spec.strip();
        try {
            if (s.startsWith(REGEX_PREFIX)) return new TextPattern(Pattern.compile(s.substring(REGEX_PREFIX.length()).strip()));
            var re = new StringBuilder();
            Matcher m = LineFormat.PLACEHOLDER.matcher(s);
            int at = 0;
            while (m.find()) {
                if (m.start() > at) re.append(Pattern.quote(s.substring(at, m.start())));
                re.append("(?<").append(m.group(1)).append(">[^\\s,;\"'()\\[\\]{}]+)");
                at = m.end();
            }
            if (at < s.length()) re.append(Pattern.quote(s.substring(at)));
            return new TextPattern(Pattern.compile(re.toString()));
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("Pattern '" + s + "' isn't valid: " + e.getDescription());
        }
    }

    public boolean captures(String name) { return regex.namedGroups().containsKey(name); }

    /** Captured values when the text matches, otherwise null. */
    public Map<String, String> match(String text) {
        Matcher m = regex.matcher(text);
        if (!m.find()) return null;
        var groups = regex.namedGroups();
        if (groups.isEmpty()) return Map.of();
        var out = new LinkedHashMap<String, String>();
        groups.entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(g -> {
            String v = m.group(g.getValue());
            if (v != null) out.put(g.getKey(), v);
        });
        return out;
    }
}
