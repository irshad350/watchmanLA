package io.github.watchmanla.store;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;

/**
 * One connection to SQLite, PostgreSQL or MySQL, shared by the watcher and the web UI; every call takes the lock.
 * A dropped server connection is reopened on the next call.
 */
public final class Database implements AutoCloseable {
    public interface Work<T> { T run() throws SQLException; }
    public interface Mapper<T> { T map(ResultSet r) throws SQLException; }
    private enum Dialect { SQLITE, POSTGRES, MYSQL }

    static final int VERSION = 2;
    /** {ID} and {LONG} differ by database; {OPTIONS} keeps MySQL case-sensitive and able to hold any character. */
    private static final String SCHEMA = """
        CREATE TABLE IF NOT EXISTS wla_source (
          id {ID}, name VARCHAR(100) NOT NULL UNIQUE, path TEXT NOT NULL, format TEXT NOT NULL,
          type VARCHAR(10) NOT NULL, brokers TEXT NOT NULL, settings_file TEXT NOT NULL){OPTIONS};
        CREATE TABLE IF NOT EXISTS wla_watch (
          id {ID}, name VARCHAR(100) NOT NULL UNIQUE, source_id BIGINT NOT NULL,
          enabled INTEGER NOT NULL, include_existing INTEGER NOT NULL, version INTEGER NOT NULL DEFAULT 1,
          definition {LONG} NOT NULL, FOREIGN KEY (source_id) REFERENCES wla_source(id)){OPTIONS};
        CREATE TABLE IF NOT EXISTS wla_watch_progress (
          watch_id BIGINT PRIMARY KEY, events BIGINT NOT NULL, unparsed BIGINT NOT NULL, without_key BIGINT NOT NULL,
          error TEXT, FOREIGN KEY (watch_id) REFERENCES wla_watch(id) ON DELETE CASCADE){OPTIONS};
        CREATE TABLE IF NOT EXISTS wla_checkpoint (
          watch_id BIGINT NOT NULL, file_key VARCHAR(300) NOT NULL, instance TEXT NOT NULL, position BIGINT NOT NULL,
          head VARCHAR(200) NOT NULL, PRIMARY KEY (watch_id, file_key),
          FOREIGN KEY (watch_id) REFERENCES wla_watch(id) ON DELETE CASCADE){OPTIONS};
        CREATE TABLE IF NOT EXISTS wla_open_flow (
          watch_id BIGINT NOT NULL, id_hash CHAR(64) NOT NULL, id {LONG} NOT NULL, state {LONG} NOT NULL,
          PRIMARY KEY (watch_id, id_hash), FOREIGN KEY (watch_id) REFERENCES wla_watch(id) ON DELETE CASCADE){OPTIONS};
        CREATE TABLE IF NOT EXISTS wla_flow (
          id {ID}, watch_id BIGINT NOT NULL, version INTEGER NOT NULL, instance TEXT NOT NULL, flow_key TEXT NOT NULL,
          status VARCHAR(20) NOT NULL, reason VARCHAR(20), severity VARCHAR(20) NOT NULL, started_at BIGINT NOT NULL,
          duration_ms BIGINT, last_step TEXT, missing_step TEXT, message TEXT, steps {LONG} NOT NULL,
          fields {LONG} NOT NULL, log_lines {LONG} NOT NULL, dropped_lines INTEGER NOT NULL, recorded_at BIGINT NOT NULL,
          FOREIGN KEY (watch_id) REFERENCES wla_watch(id) ON DELETE CASCADE){OPTIONS};
        CREATE TABLE IF NOT EXISTS wla_match_event (
          id {ID}, watch_id BIGINT NOT NULL, version INTEGER NOT NULL, instance TEXT NOT NULL, at BIGINT NOT NULL,
          fields {LONG} NOT NULL, line {LONG} NOT NULL, recorded_at BIGINT NOT NULL,
          FOREIGN KEY (watch_id) REFERENCES wla_watch(id) ON DELETE CASCADE){OPTIONS};
        CREATE TABLE IF NOT EXISTS wla_setting (name VARCHAR(50) PRIMARY KEY, value VARCHAR(200) NOT NULL){OPTIONS};
        CREATE INDEX wla_flow_recent ON wla_flow(watch_id, version, started_at);
        CREATE INDEX wla_flow_status ON wla_flow(status, started_at);
        CREATE INDEX wla_flow_recorded ON wla_flow(recorded_at);
        CREATE INDEX wla_match_recent ON wla_match_event(watch_id, version, at);
        CREATE INDEX wla_match_recorded ON wla_match_event(recorded_at);
        """;

    private final Dialect dialect;
    private final String url;
    private final Properties login = new Properties();
    private Connection c;
    private boolean inTransaction;

    /** The default: a SQLite file. */
    public Database(Path file) throws SQLException, IOException {
        Path dir = file.toAbsolutePath().getParent();
        if (!Files.exists(dir)) {
            Files.createDirectories(dir);
            // Results contain log lines, so keep them to this user.
            if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix"))
                Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
        }
        dialect = Dialect.SQLITE;
        url = "jdbc:sqlite:" + file.toAbsolutePath();
        c = connect();
        createOrUpgrade();
    }

    /** A PostgreSQL or MySQL server. The tables are created in the database named by the URL. */
    public Database(String jdbcUrl, String user, String password) throws SQLException {
        if (jdbcUrl.startsWith("jdbc:postgresql:")) {
            dialect = Dialect.POSTGRES;
            url = jdbcUrl;
            login.setProperty("reWriteBatchedInserts", "true");
        } else if (jdbcUrl.startsWith("jdbc:mysql:") || jdbcUrl.startsWith("jdbc:mariadb:")) {
            dialect = Dialect.MYSQL;
            // The bundled MariaDB driver speaks to MySQL too, but only accepts its URLs when told to.
            url = jdbcUrl.startsWith("jdbc:mysql:") && !jdbcUrl.contains("permitMysqlScheme")
                    ? jdbcUrl + (jdbcUrl.contains("?") ? "&" : "?") + "permitMysqlScheme" : jdbcUrl;
        } else {
            throw new SQLException("The database URL must start with jdbc:postgresql: or jdbc:mysql:");
        }
        if (user != null) login.setProperty("user", user);
        if (password != null) login.setProperty("password", password);
        c = connect();
        createOrUpgrade();
    }

    private Connection connect() throws SQLException {
        Connection made = DriverManager.getConnection(url, login);
        try (var s = made.createStatement()) {
            switch (dialect) {
                case SQLITE -> {
                    for (String p : List.of("journal_mode = WAL", "synchronous = NORMAL", "foreign_keys = ON", "busy_timeout = 5000"))
                        s.execute("PRAGMA " + p);
                }
                // Two copies of the app on one database would each record every result.
                case POSTGRES -> requireLock(s, "SELECT pg_try_advisory_lock(8710301)");
                case MYSQL -> requireLock(s, "SELECT GET_LOCK(LEFT(CONCAT('watchmanla_', DATABASE()), 64), 0)");
            }
        } catch (SQLException e) {
            made.close();
            throw e;
        }
        return made;
    }

    private static void requireLock(Statement s, String sql) throws SQLException {
        try (var r = s.executeQuery(sql)) {
            if (!r.next() || !r.getBoolean(1)) throw new SQLException("Another watchmanLA is already using this database");
        }
    }

    private void createOrUpgrade() throws SQLException {
        try {
            if (dialect == Dialect.SQLITE) {
                int version = one("PRAGMA user_version", r -> r.getInt(1));
                if (version > VERSION) throw newer();
                if (version == VERSION) return;
                tx(() -> {
                    if (version == 1) upgradeFromV1(); else create();
                    exec("PRAGMA user_version = " + VERSION);
                    return null;
                });
            } else {
                exec("CREATE TABLE IF NOT EXISTS wla_schema (version INTEGER NOT NULL)");
                Integer version = one("SELECT version FROM wla_schema", r -> r.getInt(1));
                if (version != null && version > VERSION) throw newer();
                if (version != null) return;
                create();
                exec("INSERT INTO wla_schema VALUES(?)", VERSION);
            }
        } catch (IllegalStateException e) {
            throw new SQLException("Couldn't set up the database: " + e.getMessage(), e);
        }
    }

    private static SQLException newer() { return new SQLException("This database was created by a newer version of watchmanLA"); }

    private void create() throws SQLException {
        String schema = SCHEMA
                .replace("{ID}", switch (dialect) {
                    case SQLITE -> "INTEGER PRIMARY KEY";
                    case POSTGRES -> "BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY";
                    case MYSQL -> "BIGINT AUTO_INCREMENT PRIMARY KEY";
                })
                .replace("{LONG}", dialect == Dialect.MYSQL ? "LONGTEXT" : "TEXT")
                .replace("{OPTIONS}", dialect == Dialect.MYSQL ? " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin" : "");
        for (String statement : schema.split(";\\s*\n")) {
            if (statement.isBlank()) continue;
            try (var s = connection().createStatement()) {
                s.execute(statement);
            } catch (SQLException e) {
                // MySQL can't create a table set atomically, so a retry may find an index already there.
                if (!(dialect == Dialect.MYSQL && e.getErrorCode() == 1061)) throw e;
            }
        }
    }

    /** Version 1 was SQLite only and used names that other databases reserve. */
    private void upgradeFromV1() throws SQLException {
        for (String table : List.of("source", "watch", "watch_progress", "checkpoint", "flow", "match_event", "setting"))
            exec("ALTER TABLE " + table + " RENAME TO wla_" + table);
        exec("ALTER TABLE wla_source ADD COLUMN type VARCHAR(10) NOT NULL DEFAULT 'FILE'");
        exec("ALTER TABLE wla_source ADD COLUMN brokers TEXT NOT NULL DEFAULT ''");
        exec("ALTER TABLE wla_source ADD COLUMN settings_file TEXT NOT NULL DEFAULT ''");
        exec("ALTER TABLE wla_checkpoint RENAME COLUMN offset TO position");
        exec("ALTER TABLE wla_flow RENAME COLUMN lines TO log_lines");
        exec("ALTER TABLE wla_setting RENAME COLUMN key TO name");
        for (String index : List.of("flow_recent", "flow_status", "flow_recorded", "match_recent", "match_recorded"))
            exec("DROP INDEX " + index);
        var open = list("SELECT watch_id, id, state FROM open_flow", r -> new Object[]{r.getLong(1), r.getString(2), r.getString(3)});
        exec("DROP TABLE open_flow");
        create();
        for (Object[] o : open)
            exec("INSERT INTO wla_open_flow(watch_id,id_hash,id,state) VALUES(?,?,?,?)", o[0], hash((String) o[1]), o[1], o[2]);
    }

    /** A fixed-length key for values too long to index. */
    static String hash(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A condition that is true when a column contains the parameter, ignoring case. */
    String contains(String column) {
        return (dialect == Dialect.POSTGRES ? "strpos" : "instr") + "(lower(" + column + "),lower(?))>0";
    }

    public synchronized <T> T tx(Work<T> work) {
        try {
            Connection tx = connection();
            tx.setAutoCommit(false);
            inTransaction = true;
            try {
                T result = work.run();
                tx.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                try { tx.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            } finally {
                inTransaction = false;
                try { tx.setAutoCommit(true); } catch (SQLException ignored) { /* dropped below */ }
            }
        } catch (SQLException e) {
            throw wrap(e);
        } catch (RuntimeException e) {
            dropIfBroken();
            throw e;
        }
    }

    public synchronized int exec(String sql, Object... args) {
        try (var s = prepare(sql, Statement.NO_GENERATED_KEYS, args)) {
            s.execute();
            return s.getUpdateCount();
        } catch (SQLException e) {
            throw wrap(e);
        }
    }

    /** Runs one statement for many rows in as few round trips as the driver allows. */
    public synchronized void batch(String sql, List<Object[]> rows) {
        if (rows.isEmpty()) return;
        try (var s = connection().prepareStatement(sql)) {
            for (Object[] row : rows) {
                bind(s, row);
                s.addBatch();
            }
            s.executeBatch();
        } catch (SQLException e) {
            throw wrap(e);
        }
    }

    /** Inserts into a table whose first column is a generated id, and returns it. */
    public synchronized long insert(String sql, Object... args) {
        try (var s = prepare(sql, Statement.RETURN_GENERATED_KEYS, args)) {
            s.executeUpdate();
            try (var keys = s.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        } catch (SQLException e) {
            throw wrap(e);
        }
    }

    public synchronized <T> List<T> list(String sql, Mapper<T> mapper, Object... args) {
        try (var s = prepare(sql, Statement.NO_GENERATED_KEYS, args); var r = s.executeQuery()) {
            var out = new ArrayList<T>();
            while (r.next()) out.add(mapper.map(r));
            return out;
        } catch (SQLException e) {
            throw wrap(e);
        }
    }

    public <T> T one(String sql, Mapper<T> mapper, Object... args) {
        var l = list(sql, mapper, args);
        return l.isEmpty() ? null : l.getFirst();
    }

    private Connection connection() throws SQLException {
        if (c == null) c = connect();
        return c;
    }

    private PreparedStatement prepare(String sql, int keys, Object[] args) throws SQLException {
        var s = connection().prepareStatement(sql, keys);
        bind(s, args);
        return s;
    }

    private static void bind(PreparedStatement s, Object[] args) throws SQLException {
        for (int i = 0; i < args.length; i++) {
            Object a = args[i];
            if (a instanceof Boolean b) a = b ? 1 : 0;
            // PostgreSQL rejects the NUL character, which does turn up in damaged logs.
            else if (a instanceof String text && text.indexOf(0) >= 0) a = text.replace("\0", "");
            s.setObject(i + 1, a);
        }
    }

    private void dropIfBroken() {
        if (inTransaction || c == null || dialect == Dialect.SQLITE) return;
        try {
            if (c.isValid(2)) return;
            c.close();
        } catch (SQLException ignored) {
            // already unusable
        }
        c = null;
    }

    private RuntimeException wrap(SQLException e) {
        dropIfBroken();
        String m = String.valueOf(e.getMessage());
        boolean duplicate = "23505".equals(e.getSQLState()) || e.getErrorCode() == 1062 && dialect == Dialect.MYSQL
                || m.contains("UNIQUE constraint failed");
        if (duplicate && m.contains("name")) return new IllegalArgumentException("That name is already in use");
        return new IllegalStateException(m, e);
    }

    @Override public synchronized void close() throws SQLException {
        if (c != null) c.close();
    }
}
