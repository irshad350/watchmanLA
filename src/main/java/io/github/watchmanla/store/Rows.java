package io.github.watchmanla.store;

import io.github.watchmanla.engine.Watch;

/** Configuration as stored. */
public final class Rows {
    public enum SourceType { FILE, KAFKA }
    /**
     * @param path         a file path or glob, or the Kafka topic
     * @param brokers      Kafka bootstrap servers; empty for files
     * @param settingsFile optional Kafka client properties file, so passwords stay out of the database and the UI
     */
    public record SourceRow(long id, String name, SourceType type, String path, String format, String brokers,
                            String settingsFile) {
        public static SourceRow file(String name, String path, String format) {
            return new SourceRow(0, name, SourceType.FILE, path, format, "", "");
        }
    }
    /** @param version goes up when the rules change, so statistics never mix old and new steps */
    public record WatchRow(long id, String name, long sourceId, boolean enabled, boolean includeExisting,
                           int version, Watch definition) {}
    public record Counters(long events, long unparsed, long withoutKey, String error) {}
    public record Settings(int retentionDays, int pollMs) {
        public Settings {
            if (retentionDays < 1 || retentionDays > 3650) throw new IllegalArgumentException("Keep results for 1 to 3650 days");
            if (pollMs < 200 || pollMs > 60_000) throw new IllegalArgumentException("Check logs every 200 to 60000 ms");
        }
    }
    private Rows() {}
}
