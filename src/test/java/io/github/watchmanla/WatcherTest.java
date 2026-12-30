package io.github.watchmanla;

import static org.junit.jupiter.api.Assertions.*;

import io.github.watchmanla.engine.Watch;
import io.github.watchmanla.store.*;
import io.github.watchmanla.web.WebServer;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class WatcherTest {
    static final String FORMAT = "{timestamp} - {thread} - {class} - {message}";
    @TempDir Path dir;
    Path log;
    Database db;
    Store store;
    Watcher watcher;

    @BeforeEach void open() throws Exception {
        TestDatabase.clear();
        log = dir.resolve("app.log");
        start();
    }

    void start() throws Exception {
        db = TestDatabase.open(dir);
        store = new Store(db);
        watcher = new Watcher(store);
    }

    @AfterEach void close() throws Exception { watcher.close(); db.close(); }

    void restart() throws Exception { close(); start(); }

    void write(Path p, String... lines) throws Exception {
        for (String l : lines) Files.writeString(p, l + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
    static String line(String time, String thread, String msg) { return "2026-01-05 " + time + " - " + thread + " - c.a.Orders - " + msg; }

    void poll() { for (int i = 0; i < 3; i++) while (watcher.pollAll()) { } }

    static Watch orders(String groupBy, String... steps) {
        return new Watch(Watch.Type.SEQUENCE, null, groupBy, steps[0], List.of(steps).subList(1, steps.length - 1),
                steps[steps.length - 1], 10_000L, null, null).validated();
    }
    long watch(Watch w, boolean existing) {
        long s = store.addSource("s" + System.nanoTime(), log.toString(), FORMAT);
        return store.addWatch("w" + s, s, existing, w);
    }
    static final Watch CALL = orders("thread", "Received", "Validated", "Responded");

    List<Map<String, Object>> flows(long id) { return store.flows(id, null, null, 100, 0).reversed(); }

    @Test void separatesInterleavedThreadsAndReportsReuse() throws Exception {
        long id = watch(CALL, true);
        write(log, line("10:00:00", "exec-1", "Received"), line("10:00:00", "exec-2", "Received"),
                line("10:00:01", "exec-1", "Validated"), line("10:00:01", "exec-2", "Validated"),
                line("10:00:02", "exec-1", "Responded"),
                line("10:00:03", "exec-2", "Received"), line("10:00:04", "exec-2", "Validated"), line("10:00:05", "exec-2", "Responded"));
        poll();
        var f = flows(id);
        assertEquals(3, f.size());
        assertEquals(2, f.stream().filter(x -> x.get("status").equals("COMPLETED")).count());
        var bad = f.stream().filter(x -> x.get("status").equals("INCOMPLETE")).findFirst().orElseThrow();
        assertEquals("RESTARTED", bad.get("reason"));
        assertEquals("exec-2", bad.get("key"));
        assertEquals("Stopped after 'Validated', expected 'Responded'", bad.get("message"));
    }

    @Test void timesOutByLogClockAndIgnoresLateEnd() throws Exception {
        long id = watch(CALL, true);
        write(log, line("10:00:00", "exec-1", "Received"), line("10:00:11", "exec-1", "Validated"), line("10:00:12", "exec-1", "Responded"));
        poll();
        assertEquals(1, flows(id).size());
        assertEquals("TIMEOUT", flows(id).getFirst().get("reason"));
        assertEquals("Validated", flows(id).getFirst().get("missingStep"));
    }

    @Test void reportsSkippedStep() throws Exception {
        long id = watch(CALL, true);
        write(log, line("10:00:00", "exec-1", "Received"), line("10:00:01", "exec-1", "Responded"));
        poll();
        assertEquals("SKIPPED", flows(id).getFirst().get("reason"));
    }

    @Test void silenceTimesOutOnlyAfterWaiting() throws Exception {
        long id = watch(new Watch(Watch.Type.SEQUENCE, null, "thread", "Received", List.of(), "Responded", 1L,
                "Call on {thread} died after {lastStep}", null).validated(), true);
        write(log, line("10:00:00", "exec-1", "Received"));
        poll();
        assertEquals(0, flows(id).size());
        Thread.sleep(3_100);
        poll();
        assertEquals("Call on exec-1 died after Received", flows(id).getFirst().get("message"));
    }

    @Test void openFlowsSurviveRestartWithoutRepeats() throws Exception {
        long id = watch(CALL, true);
        write(log, line("10:00:00", "exec-1", "Received"), line("10:00:01", "exec-1", "Validated"));
        watcher.pollAll(); // the last entry is still held back here
        restart();
        write(log, line("10:00:02", "exec-1", "Responded"));
        poll();
        restart();
        poll();
        assertEquals(1, flows(id).size());
        assertEquals("COMPLETED", flows(id).getFirst().get("status"));
        assertEquals(2000L, ((Number) flows(id).getFirst().get("durationMs")).longValue());
        assertEquals(3, ((List<?>) store.flow((long) flows(id).getFirst().get("id")).get("lines")).size());
    }

    @Test void followsFlowAcrossRotation() throws Exception {
        long id = watch(CALL, true);
        write(log, line("10:00:00", "exec-1", "Received"));
        poll();
        write(log, line("10:00:01", "exec-1", "Validated")); // unread when the file is rotated away
        Files.move(log, dir.resolve("app.log.1"));
        write(log, line("10:00:02", "exec-1", "Responded"));
        poll();
        assertEquals(1, flows(id).size());
        assertEquals("COMPLETED", flows(id).getFirst().get("status"));
    }

    @Test void keepsStackTraceWithItsEntryAndWaitsForPartialLines() throws Exception {
        long id = watch(new Watch(Watch.Type.MATCH, "NullPointerException", null, null, null, null, null, null, null).validated(), true);
        write(log, line("10:00:00", "exec-1", "Failed"), "java.lang.NullPointerException: x", "\tat c.a.Orders.place(Orders.java:7)");
        Files.writeString(log, line("10:00:01", "exec-2", "Half"), StandardOpenOption.APPEND);
        watcher.pollAll();
        Files.writeString(log, " written\n", StandardOpenOption.APPEND);
        poll();
        var m = store.matches(id, null, 10, 0);
        assertEquals(1, m.size());
        assertTrue(((String) m.getFirst().get("line")).endsWith("(Orders.java:7)"));
        assertEquals("exec-1", ((Map<?, ?>) m.getFirst().get("fields")).get("thread"));
        assertEquals(2, store.counters(id).events());
        assertEquals(0, store.counters(id).unparsed());
    }

    @Test void groupsByBusinessIdAcrossThreadsAndFiles() throws Exception {
        long s = store.addSource("s", dir + "/*.log", FORMAT);
        long id = store.addWatch("w", s, true, orders("orderId", "started order={orderId}", "charged {orderId}", "completed order={orderId}"));
        write(dir.resolve("a.log"), line("10:00:00", "exec-1", "started order=A1"), line("10:00:00", "exec-1", "started order=B2"));
        poll();
        write(dir.resolve("b.log"), line("10:00:01", "pool-1", "charged A1"), line("10:00:02", "pool-2", "completed order=A1"));
        poll();
        assertEquals(1, flows(id).size());
        assertEquals("A1", flows(id).getFirst().get("key"));
        assertEquals("COMPLETED", flows(id).getFirst().get("status"));
    }

    @Test void canStartWithNewLinesOnlyThenReplay() throws Exception {
        write(log, line("10:00:00", "exec-1", "Received"), line("10:00:01", "exec-1", "Validated"), line("10:00:01", "exec-1", "Responded"));
        long id = watch(CALL, false);
        poll();
        assertEquals(0, flows(id).size());
        write(log, line("11:00:00", "exec-1", "Received"), line("11:00:01", "exec-1", "Validated"), line("11:00:01", "exec-1", "Responded"));
        poll();
        assertEquals(1, flows(id).size());
        watcher.change(() -> { store.resetWatch(id); return null; });
        poll();
        assertEquals(2, flows(id).size());
    }

    @Test void readsLargeFilesAcrossChunksAndTestMatchesLive() throws Exception {
        var sb = new StringBuilder();
        for (int i = 0; i < 20_000; i++) {
            String t = "%02d:%02d:%02d".formatted(i / 3600, i / 60 % 60, i % 60);
            sb.append(line(t, "exec-" + i % 7, "Received " + "x".repeat(60))).append('\n')
              .append(line(t, "exec-" + i % 7, "Validated")).append('\n');
            if (i % 10 != 0) sb.append(line(t, "exec-" + i % 7, "Responded")).append('\n');
        }
        Files.writeString(log, sb);
        long id = watch(CALL, true);
        poll();
        var totals = (Map<?, ?>) store.watchDetail(id).get("totals");
        assertEquals(18_000L, totals.get("completed"));
        // The last failing calls stay open until newer log lines or silence prove them dead.
        assertEquals(2_000L, (long) totals.get("incomplete") + (long) totals.get("open"));
        var t = Watcher.test(store.source(store.watch(id).sourceId()), "t", CALL);
        assertEquals(18_000, t.completed());
        assertEquals(2_000, t.incomplete() + t.open());
        assertEquals(58_000, t.events());
    }

    @Test void apiValidatesAndRejectsOtherSites() throws Exception {
        try (var web = new WebServer(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), store, watcher); var http = HttpClient.newHttpClient()) {
            web.start();
            String base = "http://127.0.0.1:" + web.port();
            assertEquals(200, http.send(HttpRequest.newBuilder(URI.create(base + "/api/overview")).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            var form = HttpRequest.newBuilder(URI.create(base + "/api/preview")).header("Content-Type", "text/plain")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"path\":\"/etc/passwd\"}")).build();
            assertEquals(403, http.send(form, HttpResponse.BodyHandlers.ofString()).statusCode());
            try (var raw = new Socket("127.0.0.1", web.port())) {
                raw.getOutputStream().write("GET /api/overview HTTP/1.1\r\nHost: evil.example\r\nConnection: close\r\n\r\n".getBytes());
                assertTrue(new String(raw.getInputStream().readAllBytes()).startsWith("HTTP/1.1 403"));
            }
            long s = store.addSource("s", log.toString(), "{timestamp} {message}");
            var bad = HttpRequest.newBuilder(URI.create(base + "/api/watches")).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(Json.write(Map.of("name", "x", "sourceId", s, "definition", CALL)))).build();
            var res = http.send(bad, HttpResponse.BodyHandlers.ofString());
            assertEquals(400, res.statusCode());
            assertTrue(res.body().contains("Can't group by thread"), res.body());
        }
    }
}
