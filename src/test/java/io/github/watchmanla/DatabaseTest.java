package io.github.watchmanla;

import static org.junit.jupiter.api.Assertions.*;

import io.github.watchmanla.store.*;
import io.github.watchmanla.store.Rows.SourceType;
import java.nio.file.Path;
import java.sql.DriverManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class DatabaseTest {
    @TempDir Path dir;

    @Test void upgradesAVersion1SqliteFileKeepingItsContents() throws Exception {
        Path file = dir.resolve("old.db");
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + file); var s = c.createStatement()) {
            for (String sql : new String[]{
                    "CREATE TABLE source (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE, path TEXT NOT NULL, format TEXT NOT NULL)",
                    "CREATE TABLE watch (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE, source_id INTEGER NOT NULL REFERENCES source(id), enabled INTEGER NOT NULL, include_existing INTEGER NOT NULL, version INTEGER NOT NULL DEFAULT 1, definition TEXT NOT NULL)",
                    "CREATE TABLE watch_progress (watch_id INTEGER PRIMARY KEY REFERENCES watch(id) ON DELETE CASCADE, events INTEGER NOT NULL, unparsed INTEGER NOT NULL, without_key INTEGER NOT NULL, error TEXT)",
                    "CREATE TABLE checkpoint (watch_id INTEGER NOT NULL REFERENCES watch(id) ON DELETE CASCADE, file_key TEXT NOT NULL, instance TEXT NOT NULL, offset INTEGER NOT NULL, head TEXT NOT NULL, PRIMARY KEY (watch_id, file_key))",
                    "CREATE TABLE open_flow (watch_id INTEGER NOT NULL REFERENCES watch(id) ON DELETE CASCADE, id TEXT NOT NULL, state TEXT NOT NULL, PRIMARY KEY (watch_id, id))",
                    "CREATE TABLE flow (id INTEGER PRIMARY KEY, watch_id INTEGER NOT NULL REFERENCES watch(id) ON DELETE CASCADE, version INTEGER NOT NULL, instance TEXT NOT NULL, flow_key TEXT NOT NULL, status TEXT NOT NULL, reason TEXT, severity TEXT NOT NULL, started_at INTEGER NOT NULL, duration_ms INTEGER, last_step TEXT, missing_step TEXT, message TEXT, steps TEXT NOT NULL, fields TEXT NOT NULL, lines TEXT NOT NULL, dropped_lines INTEGER NOT NULL, recorded_at INTEGER NOT NULL)",
                    "CREATE INDEX flow_recent ON flow(watch_id, version, started_at)", "CREATE INDEX flow_status ON flow(status, started_at)",
                    "CREATE INDEX flow_recorded ON flow(recorded_at)",
                    "CREATE TABLE match_event (id INTEGER PRIMARY KEY, watch_id INTEGER NOT NULL REFERENCES watch(id) ON DELETE CASCADE, version INTEGER NOT NULL, instance TEXT NOT NULL, at INTEGER NOT NULL, fields TEXT NOT NULL, line TEXT NOT NULL, recorded_at INTEGER NOT NULL)",
                    "CREATE INDEX match_recent ON match_event(watch_id, version, at)", "CREATE INDEX match_recorded ON match_event(recorded_at)",
                    "CREATE TABLE setting (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
                    "INSERT INTO source VALUES(1,'app','/var/log/a.log','{message}')",
                    "INSERT INTO watch VALUES(1,'w',1,1,1,1,'{\"type\":\"MATCH\",\"pattern\":\"x\"}')",
                    "INSERT INTO checkpoint VALUES(1,'ino','/var/log/a.log',42,'ab')",
                    "INSERT INTO open_flow VALUES(1,'a' || char(10) || 'exec-1','{\"key\":\"exec-1\"}')",
                    "INSERT INTO setting VALUES('retentionDays','7')",
                    "PRAGMA user_version = 1"})
                s.execute(sql);
        }
        for (int run = 0; run < 2; run++) {
            try (var db = new Database(file)) {
                var store = new Store(db);
                assertEquals(SourceType.FILE, store.source(1).type());
                assertEquals(42, store.checkpoints(1).getFirst().offset());
                assertEquals("exec-1", store.openFlows(1).get("a\nexec-1").key);
                assertEquals(7, store.settings().retentionDays());
            }
        }
        // Foreign keys must follow the renamed tables.
        try (var db = new Database(file)) {
            var store = new Store(db);
            store.deleteWatch(1);
            assertTrue(store.checkpoints(1).isEmpty());
        }
    }

    @Test void rejectsDuplicateNamesAndUnknownUrls() throws Exception {
        TestDatabase.clear();
        try (var db = TestDatabase.open(dir)) {
            var store = new Store(db);
            store.addSource("a", "/x", "{message}");
            assertEquals("That name is already in use",
                    assertThrows(IllegalArgumentException.class, () -> store.addSource("a", "/y", "{message}")).getMessage());
        }
        assertThrows(java.sql.SQLException.class, () -> new Database("jdbc:oracle:thin:@x", null, null));
    }
}
