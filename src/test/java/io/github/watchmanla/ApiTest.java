package io.github.watchmanla;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.watchmanla.store.*;
import io.github.watchmanla.web.WebServer;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** What the UI can ask for, including the ways it can get it wrong. */
class ApiTest {
    @TempDir Path dir;
    Database db;
    Store store;
    Watcher watcher;
    WebServer web;
    final HttpClient http = HttpClient.newHttpClient();
    Path log;

    @BeforeEach void open() throws Exception {
        TestDatabase.clear();
        db = TestDatabase.open(dir);
        store = new Store(db);
        watcher = new Watcher(store);
        web = new WebServer(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), store, watcher);
        web.start();
        log = Files.writeString(dir.resolve("a.log"), "2026-01-05 10:00:00 boom\n");
    }

    @AfterEach void close() throws Exception { web.close(); watcher.close(); db.close(); http.close(); }

    record Reply(int status, JsonNode body) {
        String error() { return body.path("error").asText(); }
    }

    Reply call(String method, String path, Object body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + web.port() + path))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body instanceof String s ? s : Json.write(body))).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), Json.MAPPER.readTree(response.body()));
    }

    Map<String, Object> source(String name) { return Map.of("name", name, "path", log.toString(), "format", "{timestamp} {message}"); }
    Map<String, Object> watch(long source, String pattern) {
        return Map.of("name", "w", "sourceId", source, "definition", Map.of("type", "MATCH", "pattern", pattern));
    }
    long matches(long id) throws Exception { return call("GET", "/api/watches/" + id, null).body().at("/totals/matches").asLong(); }
    void poll() { for (int i = 0; i < 3; i++) while (watcher.pollAll()) { } }

    @Test void createsEditsPausesReplaysAndDeletes() throws Exception {
        long s = call("POST", "/api/sources", source("app")).body().get("id").asLong();
        long w = call("POST", "/api/watches", watch(s, "boom")).body().get("id").asLong();
        poll();
        assertEquals(1, matches(w));

        assertEquals(200, call("PUT", "/api/watches/" + w + "/enabled", Map.of("enabled", false)).status());
        Files.writeString(log, "2026-01-05 10:00:01 boom\n", StandardOpenOption.APPEND);
        poll();
        assertEquals(1, matches(w), "paused watches don't read");
        call("PUT", "/api/watches/" + w + "/enabled", Map.of("enabled", true));
        poll();
        assertEquals(2, matches(w), "resuming carries on where it stopped");

        call("PUT", "/api/watches/" + w, watch(s, "bang"));
        assertEquals(0, matches(w), "changed rules start fresh");
        call("POST", "/api/watches/" + w + "/replay", Map.of());
        Files.writeString(log, "2026-01-05 10:00:02 bang\n", StandardOpenOption.APPEND);
        poll();
        assertEquals(1, matches(w));

        assertEquals("Delete the 1 watch using this source first", call("DELETE", "/api/sources/" + s, null).error());
        assertEquals(200, call("DELETE", "/api/watches/" + w, null).status());
        assertEquals(200, call("DELETE", "/api/sources/" + s, null).status());
        assertEquals(404, call("GET", "/api/watches/" + w, null).status());
    }

    String status(int port, String host) throws Exception {
        try (var raw = new Socket("127.0.0.1", port)) {
            raw.getOutputStream().write(("GET /api/settings HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n\r\n").getBytes());
            return new String(raw.getInputStream().readAllBytes()).substring(9, 12);
        }
    }

    @Test void answersOnlyToAllowedHostsWhenListeningEverywhere() throws Exception {
        try (var open = new WebServer(new InetSocketAddress("0.0.0.0", 0), store, watcher, List.of("Logs.example.com"))) {
            open.start();
            assertEquals("200", status(open.port(), "localhost:7070"));
            assertEquals("200", status(open.port(), "logs.example.com"));
            assertEquals("403", status(open.port(), "evil.example"));
            assertEquals("403", status(open.port(), "logs.example.com.evil.example"));
        }
    }

    @Test void explainsMistakes() throws Exception {
        long s = call("POST", "/api/sources", source("app")).body().get("id").asLong();
        assertEquals("That name is already in use", call("POST", "/api/sources", source("app")).error());
        assertEquals("Add a name", call("POST", "/api/sources", source(" ")).error());
        assertEquals("Add the path to a log file", call("POST", "/api/sources", Map.of("name", "x", "path", "")).error());
        assertEquals("The log format needs a {message} placeholder",
                call("POST", "/api/sources", Map.of("name", "x", "path", "/a", "format", "{thread}")).error());
        assertEquals("Add the Kafka server address, such as localhost:9092",
                call("POST", "/api/sources", Map.of("name", "x", "type", "KAFKA", "path", "t")).error());
        assertEquals("A pattern can't be empty", call("POST", "/api/watches", watch(s, "")).error());
        assertTrue(call("POST", "/api/watches", watch(s, "regex:(")).error().contains("isn't valid"));
        assertEquals("Set how long the flow may take", call("POST", "/api/watches", Map.of("name", "f", "sourceId", s,
                "definition", Map.of("type", "SEQUENCE", "groupBy", "id", "start", "a {id}", "end", "b {id}"))).error());
        assertEquals(404, call("POST", "/api/watches", watch(999, "x")).status());
        assertEquals(400, call("POST", "/api/watches", "{not json").status());
        assertEquals(400, call("PUT", "/api/settings", Map.of("retentionDays", 0, "pollMs", 1000)).status());
    }

    @Test void savesSettingsAndDeletesOldResults() throws Exception {
        assertEquals(200, call("PUT", "/api/settings", Map.of("retentionDays", 7, "pollMs", 500)).status());
        assertEquals(7, call("GET", "/api/settings", null).body().get("retentionDays").asInt());
        long s = call("POST", "/api/sources", source("app")).body().get("id").asLong();
        long w = call("POST", "/api/watches", watch(s, "boom")).body().get("id").asLong();
        poll();
        assertEquals(0, store.purge(7));
        db.exec("UPDATE wla_match_event SET recorded_at = recorded_at - ?", 8 * 86_400_000L);
        assertEquals(1, store.purge(7));
        assertEquals(0, matches(w));
    }

    @Test void testsAWatchWithoutSavingAndPreviewsAFormat() throws Exception {
        long s = call("POST", "/api/sources", source("app")).body().get("id").asLong();
        var tried = call("POST", "/api/watches/test", watch(s, "boom")).body();
        assertEquals(1, tried.get("matches").asInt());
        assertEquals(0, call("GET", "/api/overview", null).body().get("watches").size());
        var preview = call("POST", "/api/preview", Map.of("path", log.toString(), "format", "")).body();
        assertEquals("{timestamp} {message}", preview.get("suggested").asText());
    }
}
