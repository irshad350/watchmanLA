package io.github.watchmanla.parse;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;

/** Recognises the timestamp styles commonly written by Java logging frameworks. */
final class Timestamps {
    private static final String TIME = "\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d{1,9})?";
    static final String REGEX =
            "\\d{4}-\\d{2}-\\d{2}[T ]" + TIME + "(?:Z|\\s?[+-]\\d{2}:?\\d{2})?"
            + "|\\d{4}/\\d{2}/\\d{2} " + TIME
            + "|\\d{2}[-/][A-Za-z]{3}[-/]\\d{4}[ :]" + TIME + "(?: [+-]\\d{4})?"
            + "|" + TIME
            + "|\\d{13}|\\d{10}(?:\\.\\d{1,9})?";

    private static final List<DateTimeFormatter> DATED = List.of(
            formatter("yyyy-MM-dd HH:mm:ss"),
            formatter("dd-MMM-yyyy HH:mm:ss"));

    private static DateTimeFormatter formatter(String pattern) {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern)
                .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
                .optionalStart().appendOffset("+HH:mm", "Z").optionalEnd()
                .toFormatter(Locale.ENGLISH);
    }

    static OptionalLong parse(String s, ZoneId zone, long now) {
        try {
            if (s.matches("\\d{13}")) return OptionalLong.of(Long.parseLong(s));
            if (s.matches("\\d{10}(\\.\\d+)?")) return OptionalLong.of(Math.round(Double.parseDouble(s) * 1000));
            String n = s.replace(',', '.');
            if (n.indexOf(':') == 2) {
                // Time only: assume today, or yesterday when that would be in the future (just past midnight).
                LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
                LocalTime time = LocalTime.parse(n);
                long at = today.atTime(time).atZone(zone).toInstant().toEpochMilli();
                return OptionalLong.of(at > now + 60_000
                        ? today.minusDays(1).atTime(time).atZone(zone).toInstant().toEpochMilli() : at);
            }
            // Normalise separators so two formatters cover every dated style.
            n = n.replace('/', '-').replaceFirst("^(\\d{4}-\\d{2}-\\d{2})T", "$1 ")
                    .replaceFirst("^(\\d{2}-[A-Za-z]{3}-\\d{4}):", "$1 ")
                    .replaceFirst("\\s?([+-]\\d{2}):?(\\d{2})$", "$1:$2");
            for (DateTimeFormatter f : DATED) {
                try {
                    var t = f.parseBest(n, OffsetDateTime::from, LocalDateTime::from);
                    return OptionalLong.of(t instanceof OffsetDateTime o
                            ? o.toInstant().toEpochMilli()
                            : ((LocalDateTime) t).atZone(zone).toInstant().toEpochMilli());
                } catch (DateTimeException ignored) {
                    // try the next style
                }
            }
        } catch (DateTimeException | NumberFormatException ignored) {
            // not a timestamp
        }
        return OptionalLong.empty();
    }

    private Timestamps() {}
}
