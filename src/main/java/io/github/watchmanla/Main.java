package io.github.watchmanla;

import io.github.watchmanla.store.Database;
import io.github.watchmanla.store.Store;
import io.github.watchmanla.web.WebServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;

public final class Main {
    private static final String USAGE = """
            Usage: java -jar watchman-la.jar [options]
              --port <n>     Port for the web UI (default 7070)
              --host <name>  Address to listen on (default 127.0.0.1). The UI has no login and can
                             read any log file this user can, so only expose it on a trusted network.
              --allow-host <names>
                             Also answer to these host names (comma separated). Needed for any name other
                             than localhost once set, or on the default address. Also WATCHMAN_ALLOWED_HOSTS.
              --data <file>  SQLite database (default ~/.watchman-la/watchman.db)
              --db-url <url> Use PostgreSQL or MySQL instead, for example
                             jdbc:postgresql://localhost:5432/watchman
                             jdbc:mysql://localhost:3306/watchman
              --db-user <n>  Database user
            The URL and user can also be set as WATCHMAN_DB_URL and WATCHMAN_DB_USER. The password is read
            from WATCHMAN_DB_PASSWORD only, so that it doesn't show up in the process list.
            """;

    public static void main(String[] args) throws Exception {
        int port = 7070;
        String host = "127.0.0.1";
        Path data = Path.of(System.getProperty("user.home"), ".watchman-la", "watchman.db");
        String dbUrl = System.getenv("WATCHMAN_DB_URL"), dbUser = System.getenv("WATCHMAN_DB_USER");
        String allowed = System.getenv("WATCHMAN_ALLOWED_HOSTS");
        try {
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--port" -> port = Integer.parseInt(args[++i]);
                    case "--host" -> host = args[++i];
                    case "--allow-host" -> allowed = args[++i];
                    case "--data" -> data = Path.of(args[++i]);
                    case "--db-url" -> dbUrl = args[++i];
                    case "--db-user" -> dbUser = args[++i];
                    case "--help", "-h" -> { System.out.print(USAGE); return; }
                    default -> throw new IllegalArgumentException("Unknown option " + args[i]);
                }
            }
        } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
            System.err.println(e.getMessage());
            System.err.print(USAGE);
            System.exit(2);
        }

        boolean server = dbUrl != null && !dbUrl.isBlank();
        Database db;
        try {
            db = server ? new Database(dbUrl, dbUser, System.getenv("WATCHMAN_DB_PASSWORD")) : new Database(data);
        } catch (java.sql.SQLException e) {
            System.err.println("Can't open the database: " + e.getMessage());
            System.exit(1);
            return;
        }
        var store = new Store(db);
        var watcher = new Watcher(store);
        WebServer web;
        try {
            web = new WebServer(new InetSocketAddress(InetAddress.getByName(host), port), store, watcher,
                    allowed == null || allowed.isBlank() ? java.util.List.of() : java.util.List.of(allowed.split(",")));
        } catch (java.net.BindException e) {
            System.err.println("Port " + port + " is already in use. Choose another with --port.");
            System.exit(1);
            return;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                web.close();
                watcher.close();
                db.close();
            } catch (Exception e) {
                System.err.println("Shutdown: " + e);
            }
        }));
        watcher.start();
        web.start();
        System.out.println("watchmanLA is running at http://" + (host.equals("127.0.0.1") ? "localhost" : host) + ":" + web.port());
        // A URL can carry a password in its query string, so only the part before it is shown.
        System.out.println("Data: " + (server ? dbUrl.split("\\?")[0] : data.toAbsolutePath()));
    }

    private Main() {}
}
