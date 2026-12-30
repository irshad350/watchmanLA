package io.github.watchmanla.engine;

import java.util.List;
import java.util.Map;

/** A finished flow. {@code durationMs} is only set when the flow reached its last step. */
public record Flow(String instance, String key, Status status, Reason reason, long startedAt, Long durationMs,
                   String lastStep, String missingStep, String message, List<Step> steps,
                   Map<String, String> fields, List<String> lines, int droppedLines) {
    public enum Status { COMPLETED, INCOMPLETE }
    public enum Reason {
        /** Time ran out. */ TIMEOUT,
        /** A new flow began on the same key first, so this one ended without logging it. */ RESTARTED,
        /** It reached the end but some steps never appeared in order. */ SKIPPED
    }
    /** @param index 0 for the start, then 1.. for each expected step */
    public record Step(int index, long at) {}
}
