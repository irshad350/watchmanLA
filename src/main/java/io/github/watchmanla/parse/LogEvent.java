package io.github.watchmanla.parse;

import java.util.Map;

/**
 * One log entry, including any continuation lines such as a stack trace.
 *
 * @param at       event time in epoch millis, taken from the log itself when it has a timestamp
 * @param instance where it came from; thread names are only unique within an instance
 * @param text     the message plus continuation lines: what patterns are matched against
 * @param raw      the entry exactly as logged
 */
public record LogEvent(long at, String instance, String text, String raw, Map<String, String> fields) {}
