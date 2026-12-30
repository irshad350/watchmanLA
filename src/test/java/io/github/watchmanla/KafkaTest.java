package io.github.watchmanla;

import static org.junit.jupiter.api.Assertions.*;

import io.github.watchmanla.engine.Watch;
import io.github.watchmanla.store.*;
import io.github.watchmanla.store.Rows.SourceRow;
import io.github.watchmanla.store.Rows.SourceType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/** Runs when {@code WATCHMAN_TEST_KAFKA} holds the address of a broker to create throwaway topics on. */
@EnabledIfEnvironmentVariable(named = "WATCHMAN_TEST_KAFKA", matches = ".+")
class KafkaTest {
    static final String BROKERS = System.getenv("WATCHMAN_TEST_KAFKA");
    static final String FORMAT = "{timestamp} - {thread} - {message}";
    @TempDir Path dir;
    final String topic = "wla-test-" + UUID.randomUUID();
    Database db;
    Store store;
    Watcher watcher;
    KafkaProducer<String, String> producer;

    @BeforeEach void open() throws Exception {
        TestDatabase.clear();
        try (var admin = Admin.create(Map.of("bootstrap.servers", (Object) BROKERS))) {
            admin.createTopics(List.of(new NewTopic(topic, 3, (short) 1))).all().get();
        }
        producer = new KafkaProducer<>(Map.of("bootstrap.servers", BROKERS), new StringSerializer(), new StringSerializer());
        start();
    }

    void start() throws Exception {
        db = TestDatabase.open(dir);
        store = new Store(db);
        watcher = new Watcher(store);
    }

    @AfterEach void close() throws Exception { producer.close(); watcher.close(); db.close(); }

    void send(int partition, String instance, String time, String thread, String message) {
        var record = new ProducerRecord<String, String>(topic, partition, null, "2026-01-05 " + time + " - " + thread + " - " + message);
        if (instance != null) record.headers().add("instance", instance.getBytes(StandardCharsets.UTF_8));
        producer.send(record);
        producer.flush();
    }

    /** Polls until the watch has read {@code events} records, since fetches arrive when they arrive. */
    void pollUntil(long id, long events) throws Exception {
        long until = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < until) {
            watcher.pollAll();
            var c = store.counters(id);
            if (c != null && c.events() >= events) return;
            Thread.sleep(20);
        }
        fail("Read " + store.counters(id) + ", wanted " + events + " events");
    }

    long watch(Watch w, boolean existing) {
        long s = store.addSource(new SourceRow(0, "k", SourceType.KAFKA, topic, FORMAT, BROKERS, ""));
        return store.addWatch("w", s, existing, w);
    }
    static final Watch CALL = new Watch(Watch.Type.SEQUENCE, null, "thread", "Received", List.of("Validated"), "Responded", 10_000L, null, null).validated();

    List<Map<String, Object>> flows(long id) { return store.flows(id, null, null, 100, 0); }

    @Test void followsFlowsSpreadAcrossPartitionsInTimeOrder() throws Exception {
        // Each step of a call sits on a different partition, and two servers share a thread name.
        for (int i = 0; i < 20; i++) {
            String s = "10:%02d:00".formatted(i), v = "10:%02d:01".formatted(i), r = "10:%02d:02".formatted(i);
            for (String server : List.of("a", "b")) {
                send(2, server, s, "exec-1", "Received");
                send(0, server, v, "exec-1", "Validated");
                send(1, server, r, "exec-1", "Responded");
            }
        }
        long id = watch(CALL, true);
        pollUntil(id, 120);
        assertEquals(40, flows(id).stream().filter(f -> f.get("status").equals("COMPLETED")).count(), flows(id).toString());
        assertEquals(40, flows(id).size());
        var t = Watcher.test(store.source(store.watch(id).sourceId()), "t", CALL);
        assertEquals(40, t.completed());
        assertEquals(0, t.incomplete());
    }

    @Test void resumesAfterRestartWithoutRepeatsAndReplays() throws Exception {
        long id = watch(CALL, true);
        send(0, "a", "10:00:00", "exec-1", "Received");
        pollUntil(id, 1);
        close();
        producer = new KafkaProducer<>(Map.of("bootstrap.servers", BROKERS), new StringSerializer(), new StringSerializer());
        start();
        send(1, "a", "10:00:01", "exec-1", "Validated");
        send(0, "a", "10:00:02", "exec-1", "Responded");
        pollUntil(id, 3);
        assertEquals(1, flows(id).size());
        assertEquals("COMPLETED", flows(id).getFirst().get("status"));
        watcher.change(() -> { store.resetWatch(id); return null; });
        pollUntil(id, 3);
        assertEquals(1, flows(id).size());
    }

    @Test void canStartWithNewRecordsOnlyAndKeepsStackTraces() throws Exception {
        send(0, null, "10:00:00", "exec-1", "Boom old");
        long id = watch(new Watch(Watch.Type.MATCH, "Boom", null, null, null, null, null, null, null).validated(), false);
        long until = System.currentTimeMillis() + 15_000;
        while (store.counters(id) == null && System.currentTimeMillis() < until) watcher.pollAll();
        send(1, null, "10:00:01", "exec-1", "Boom new\njava.lang.IllegalStateException\n\tat A.b(A.java:1)");
        pollUntil(id, 1);
        var found = store.matches(id, "illegalstate", 10, 0);
        assertEquals(1, found.size());
        assertEquals(topic, found.getFirst().get("instance"));
        assertEquals(1, store.matches(id, null, 10, 0).size());
    }

    @Test void reportsAMissingTopic() {
        long s = store.addSource(new SourceRow(0, "k", SourceType.KAFKA, "wla-none", FORMAT, BROKERS, ""));
        var e = assertThrows(java.io.IOException.class, () -> Watcher.test(store.source(s), "t", CALL));
        assertTrue(e.getMessage().contains("wla-none") || e.getMessage().contains("Kafka"), e.getMessage());
    }

    @Test void reportsAnUnreachableServerQuickly() {
        long s = store.addSource(new SourceRow(0, "down", SourceType.KAFKA, topic, FORMAT, "127.0.0.1:1", ""));
        long started = System.currentTimeMillis();
        var e = assertThrows(java.io.IOException.class, () -> Watcher.test(store.source(s), "t", CALL));
        assertTrue(e.getMessage().contains("Kafka"), e.getMessage());
        assertTrue(System.currentTimeMillis() - started < 20_000);
    }
}
