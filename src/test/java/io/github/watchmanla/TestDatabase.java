package io.github.watchmanla;

import io.github.watchmanla.store.Database;
import java.nio.file.Path;
import java.sql.DriverManager;

/**
 * Tests use SQLite unless {@code WATCHMAN_TEST_DB_URL} names a PostgreSQL or MySQL database that may be wiped,
 * with {@code WATCHMAN_TEST_DB_USER} and {@code WATCHMAN_TEST_DB_PASSWORD} as needed.
 */
final class TestDatabase {
    static final String URL = System.getenv("WATCHMAN_TEST_DB_URL");
    static final String USER = System.getenv("WATCHMAN_TEST_DB_USER");
    static final String PASSWORD = System.getenv("WATCHMAN_TEST_DB_PASSWORD");

    static Database open(Path dir) throws Exception {
        return URL == null ? new Database(dir.resolve("data/w.db")) : new Database(URL, USER, PASSWORD);
    }

    /** Drops watchmanLA's own tables, and nothing else. */
    static void clear() throws Exception {
        if (URL == null) return;
        String url = URL.startsWith("jdbc:mysql:") ? URL + (URL.contains("?") ? "&" : "?") + "permitMysqlScheme" : URL;
        try (var c = DriverManager.getConnection(url, USER, PASSWORD); var s = c.createStatement()) {
            for (String t : new String[]{"watch_progress", "checkpoint", "open_flow", "flow", "match_event", "watch", "source", "setting", "schema"})
                s.execute("DROP TABLE IF EXISTS wla_" + t);
        }
    }
}
