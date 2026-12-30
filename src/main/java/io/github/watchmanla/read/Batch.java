package io.github.watchmanla.read;

import io.github.watchmanla.parse.LogEvent;
import java.util.List;

/**
 * Events from one poll, plus the positions that are safe to save once those events are stored.
 *
 * @param more     there is more to read straight away
 * @param caughtUp everything the source holds has been passed on, so silence means nothing was logged
 */
public record Batch(List<LogEvent> events, List<Checkpoint> checkpoints, long unparsed, boolean more, boolean caughtUp, long bytes) {}
