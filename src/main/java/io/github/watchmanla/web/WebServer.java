package io.github.watchmanla.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.watchmanla.Watcher;
import io.github.watchmanla.engine.Watch;
import io.github.watchmanla.parse.LineFormat;
import io.github.watchmanla.read.FilePaths;
import io.github.watchmanla.read.KafkaReader;
import io.github.watchmanla.store.Json;
import io.github.watchmanla.store.Rows.*;
import io.github.watchmanla.store.Store;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** JSON API and the static UI. */
public final class WebServer implements AutoCloseable {
    private static final int MAX_BODY = 1 << 20;
    private static final Map<String, String> TYPES = Map.of("html", "text/html", "js", "text/javascript", "css", "text/css", "svg", "image/svg+xml");

    record SourceInput(String name, SourceType type, String path, String format, String brokers, String settingsFile) {}
    record WatchInput(String name, long sourceId, Boolean includeExisting, Watch definition) {}
    record Enabled(boolean enabled) {}

    interface Handler { Object handle(Request r) throws IOException; }
    private record Route(String method, Pattern path, Handler handler) {}

    static final class Request {
        final HttpExchange x;
        final Matcher path;
        Request(HttpExchange x, Matcher path) { this.x = x; this.path = path; }
        long id() { return Long.parseLong(path.group(1)); }
        <T> T body(Class<T> type) throws IOException {
            byte[] b = x.getRequestBody().readNBytes(MAX_BODY + 1);
            if (b.length > MAX_BODY) throw new IllegalArgumentException("That request is too large");
            T t = Json.MAPPER.readValue(b, type);
            if (t == null) throw new IllegalArgumentException("The request is empty");
            return t;
        }
        String query(String name) {
            String q = x.getRequestURI().getRawQuery();
            if (q == null) return null;
            for (String p : q.split("&")) {
                int eq = p.indexOf('=');
                if (eq > 0 && p.substring(0, eq).equals(name)) return URLDecoder.decode(p.substring(eq + 1), StandardCharsets.UTF_8);
            }
            return null;
        }
        int number(String name, int fallback, int max) {
            String v = query(name);
            return v == null ? fallback : Math.clamp(Integer.parseInt(v), 0, max);
        }
    }

    private final List<Route> routes = new ArrayList<>();
    private final HttpServer server;
    /** Host names the UI answers to; null accepts any. */
    private final Set<String> hosts;
    private final Store store;
    private final Watcher watcher;

    public WebServer(InetSocketAddress address, Store store, Watcher watcher) throws IOException {
        this(address, store, watcher, List.of());
    }

    /** @param allowedHosts names to answer to besides localhost, for use behind Docker or a proxy */
    public WebServer(InetSocketAddress address, Store store, Watcher watcher, List<String> allowedHosts) throws IOException {
        this.store = store;
        this.watcher = watcher;
        if (address.getAddress().isLoopbackAddress() || !allowedHosts.isEmpty()) {
            var names = new HashSet<>(List.of("localhost", "127.0.0.1", "[::1]"));
            allowedHosts.forEach(h -> names.add(h.strip().toLowerCase(Locale.ROOT)));
            this.hosts = names;
        } else {
            this.hosts = null;
        }
        routes();
        server = HttpServer.create(address, 50);
        server.createContext("/", this::serve);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    }

    public void start() { server.start(); }
    public int port() { return server.getAddress().getPort(); }
    @Override public void close() { server.stop(0); }

    private void on(String method, String path, Handler h) {
        routes.add(new Route(method, Pattern.compile("/api" + path.replace("{id}", "(\\d{1,18})")), h));
    }

    private void routes() {
        on("GET", "/overview", r -> store.overview());
        on("GET", "/sources", r -> store.sources());
        on("POST", "/sources", r -> {
            SourceRow s = valid(r.body(SourceInput.class));
            return Map.of("id", watcher.change(() -> store.addSource(s)));
        });
        on("PUT", "/sources/{id}", r -> {
            SourceRow s = valid(r.body(SourceInput.class));
            long id = r.id();
            return watcher.change(() -> { store.updateSource(id, s); return ok(); });
        });
        on("DELETE", "/sources/{id}", r -> watcher.change(() -> { store.deleteSource(r.id()); return ok(); }));
        on("POST", "/preview", r -> preview(r.body(SourceInput.class)));

        on("GET", "/watches/{id}", r -> store.watchDetail(r.id()));
        on("POST", "/watches", r -> {
            WatchInput w = valid(r.body(WatchInput.class));
            return Map.of("id", watcher.change(() ->
                    store.addWatch(w.name(), w.sourceId(), !Boolean.FALSE.equals(w.includeExisting()), w.definition())));
        });
        on("PUT", "/watches/{id}", r -> {
            WatchInput w = valid(r.body(WatchInput.class));
            long id = r.id();
            return watcher.change(() -> { store.updateWatch(id, w.name(), w.sourceId(), w.definition()); return ok(); });
        });
        on("DELETE", "/watches/{id}", r -> watcher.change(() -> { store.deleteWatch(r.id()); return ok(); }));
        on("POST", "/watches/{id}/replay", r -> watcher.change(() -> { store.resetWatch(r.id()); return ok(); }));
        on("PUT", "/watches/{id}/enabled", r -> {
            boolean enabled = r.body(Enabled.class).enabled();
            return watcher.change(() -> { store.enableWatch(r.id(), enabled); return ok(); });
        });
        on("POST", "/watches/test", r -> {
            WatchInput w = r.body(WatchInput.class);
            return Watcher.test(store.source(w.sourceId()), w.name() == null ? "Test" : w.name(), definition(w));
        });
        on("GET", "/watches/{id}/flows", r -> store.flows(r.id(), r.query("status"), r.query("q"), r.number("limit", 50, 200), r.number("offset", 0, Integer.MAX_VALUE)));
        on("GET", "/watches/{id}/matches", r -> store.matches(r.id(), r.query("q"), r.number("limit", 50, 200), r.number("offset", 0, Integer.MAX_VALUE)));
        on("GET", "/flows/{id}", r -> store.flow(r.id()));

        on("GET", "/settings", r -> store.settings());
        on("PUT", "/settings", r -> { store.saveSettings(r.body(Settings.class)); return ok(); });
    }

    private static Map<String, Object> ok() { return Map.of("ok", true); }

    private static String name(String s) {
        if (s == null || s.isBlank()) throw new IllegalArgumentException("Add a name");
        if (s.length() > 100) throw new IllegalArgumentException("Use a name under 100 characters");
        return s.strip();
    }

    private static SourceRow valid(SourceInput s) {
        SourceRow row = row(s);
        LineFormat.of(row.format());
        return new SourceRow(0, name(row.name()), row.type(), row.path(), row.format(), row.brokers(), row.settingsFile());
    }

    /** Checks where the logs are, without requiring a name or a finished format. */
    private static SourceRow row(SourceInput s) {
        SourceType type = s.type() == null ? SourceType.FILE : s.type();
        boolean kafka = type == SourceType.KAFKA;
        String path = trim(s.path()), brokers = kafka ? trim(s.brokers()) : "";
        if (kafka && brokers.isEmpty()) throw new IllegalArgumentException("Add the Kafka server address, such as localhost:9092");
        if (path.isEmpty()) throw new IllegalArgumentException(kafka ? "Add the topic name" : "Add the path to a log file");
        return new SourceRow(0, trim(s.name()), type, path, trim(s.format()), brokers, kafka ? trim(s.settingsFile()) : "");
    }

    private static String trim(String s) { return s == null ? "" : s.strip(); }

    private WatchInput valid(WatchInput w) { return new WatchInput(name(w.name()), w.sourceId(), w.includeExisting(), definition(w)); }

    private Watch definition(WatchInput w) {
        if (w.definition() == null) throw new IllegalArgumentException("Describe what to watch for");
        Watch d = w.definition().validated();
        d.checkGrouping(LineFormat.of(store.source(w.sourceId()).format()));
        return d;
    }

    /** Shows how a path and format read on real lines, so mistakes surface before anything is saved. */
    private static Object preview(SourceInput input) throws IOException {
        SourceRow s = row(input);
        var out = new LinkedHashMap<String, Object>();
        List<String> tail;
        if (s.type() == SourceType.KAFKA) {
            try {
                tail = KafkaReader.tail(s.brokers(), s.path(), s.settingsFile(), 12);
            } catch (IOException e) {
                throw new IllegalArgumentException(e.getMessage());
            }
        } else {
            List<Path> files = FilePaths.resolve(s.path());
            out.put("fileCount", files.size());
            if (files.isEmpty()) { out.put("lines", List.of()); return out; }
            Path newest = files.getFirst();
            for (Path p : files) if (Files.getLastModifiedTime(p).compareTo(Files.getLastModifiedTime(newest)) > 0) newest = p;
            tail = tail(newest);
        }
        LineFormat format = LineFormat.of(s.format());
        var lines = new ArrayList<Map<String, Object>>();
        boolean any = false;
        for (String l : tail) {
            var e = format.parse(l, "", System.currentTimeMillis());
            any |= e != null;
            var m = new LinkedHashMap<String, Object>();
            m.put("raw", l.length() > 500 ? l.substring(0, 500) + "…" : l);
            m.put("fields", e == null ? null : e.fields());
            // In a topic each record stands alone, so a line that doesn't fit is never a continuation.
            m.put("continuation", e == null && any && s.type() == SourceType.FILE);
            lines.add(m);
        }
        out.put("lines", lines);
        out.put("suggested", LineFormat.suggest(tail));
        return out;
    }

    private static List<String> tail(Path p) throws IOException {
        try (var f = new RandomAccessFile(p.toFile(), "r")) {
            long from = Math.max(0, f.length() - 32 * 1024);
            byte[] b = new byte[(int) (f.length() - from)];
            f.seek(from);
            f.readFully(b);
            var lines = new ArrayList<>(new String(b, StandardCharsets.UTF_8).lines().filter(l -> !l.isBlank()).toList());
            if (from > 0 && lines.size() > 1) lines.removeFirst();
            return lines.subList(Math.max(0, lines.size() - 12), lines.size());
        }
    }

    private void serve(HttpExchange x) throws IOException {
        try (x) {
            try {
                String path = x.getRequestURI().getPath();
                if (!trusted(x)) send(x, 403, Map.of("error", "This request didn't come from the watchmanLA page"));
                else if (path.startsWith("/api/")) api(x, path);
                else file(x, path);
            } catch (IllegalArgumentException e) {
                send(x, 400, Map.of("error", String.valueOf(e.getMessage())));
            } catch (JsonProcessingException e) {
                send(x, 400, Map.of("error", "The request isn't valid"));
            } catch (NoSuchElementException e) {
                send(x, 404, Map.of("error", String.valueOf(e.getMessage())));
            } catch (IOException | RuntimeException e) {
                System.err.println("Request failed: " + x.getRequestURI() + " " + e);
                send(x, 500, Map.of("error", String.valueOf(e.getMessage())));
            }
        }
    }

    /**
     * There is no login, and the UI can show any file this user can read, so other websites open in the same
     * browser must not reach it: check Host against DNS rebinding, and require JSON so forms can't post here.
     */
    private boolean trusted(HttpExchange x) {
        String host = x.getRequestHeaders().getFirst("Host");
        if (hosts != null && (host == null || !hosts.contains(host.toLowerCase(Locale.ROOT).replaceFirst(":\\d+$", "")))) return false;
        if (x.getRequestMethod().equals("GET")) return true;
        String type = x.getRequestHeaders().getFirst("Content-Type");
        return type != null && type.startsWith("application/json");
    }

    private void api(HttpExchange x, String path) throws IOException {
        for (Route r : routes) {
            Matcher m = r.path().matcher(path);
            if (r.method().equals(x.getRequestMethod()) && m.matches()) {
                send(x, 200, r.handler().handle(new Request(x, m)));
                return;
            }
        }
        send(x, 404, Map.of("error", "Not found"));
    }

    private void file(HttpExchange x, String path) throws IOException {
        String name = path.equals("/") ? "index.html" : path.substring(1);
        if (!name.matches("[a-z]+\\.(html|js|css|svg)")) { send(x, 404, Map.of("error", "Not found")); return; }
        try (var in = WebServer.class.getResourceAsStream("/ui/" + name)) {
            if (in == null) { send(x, 404, Map.of("error", "Not found")); return; }
            bytes(x, 200, TYPES.get(name.substring(name.indexOf('.') + 1)) + "; charset=utf-8", in.readAllBytes());
        }
    }

    private void send(HttpExchange x, int status, Object body) throws IOException {
        bytes(x, status, "application/json; charset=utf-8", Json.MAPPER.writeValueAsBytes(body));
    }

    private void bytes(HttpExchange x, int status, String type, byte[] body) throws IOException {
        var h = x.getResponseHeaders();
        h.set("Content-Type", type);
        h.set("Cache-Control", "no-store");
        h.set("X-Content-Type-Options", "nosniff");
        h.set("Content-Security-Policy", "default-src 'self'; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'");
        x.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        x.getResponseBody().write(body);
    }
}
