package io.github.watchmanla.read;

import io.github.watchmanla.parse.LineFormat;
import io.github.watchmanla.parse.LogEvent;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;

/**
 * Reads every partition of a topic, one log entry per record. Positions are kept by watchmanLA rather than in a
 * consumer group, so they are saved together with the results and nothing is committed to the cluster.
 *
 * <p>Partitions arrive in no particular order relative to each other, and a flow may span several, so entries
 * are merged by time: one is held back while a partition that is still behind might deliver an earlier one.
 */
public final class KafkaReader implements SourceReader {
    private static final int MAX_BUFFERED = 5_000;
    private static final Duration WAIT = Duration.ofMillis(100);

    private record Pending(long offset, LogEvent event) {}

    private static final class Partition {
        final Deque<Pending> waiting = new ArrayDeque<>();
        long latest = Long.MIN_VALUE;
    }

    private final String topic;
    private final LineFormat format;
    private final KafkaConsumer<byte[], byte[]> consumer;
    private final Map<Integer, Long> saved = new HashMap<>();
    private final Map<TopicPartition, Partition> partitions = new LinkedHashMap<>();
    private boolean skipExisting;
    private long refreshedAt;

    public KafkaReader(String brokers, String topic, String settingsFile, LineFormat format,
                       List<Checkpoint> checkpoints, boolean skipExisting) throws IOException {
        this.topic = topic;
        this.format = format;
        this.skipExisting = skipExisting;
        checkpoints.forEach(c -> saved.put(Integer.parseInt(c.fileKey()), c.offset()));
        this.consumer = consumer(brokers, settingsFile);
    }

    static KafkaConsumer<byte[], byte[]> consumer(String brokers, String settingsFile) throws IOException {
        var config = new Properties();
        // Fail quickly: one unreachable cluster mustn't hold up the other watches.
        config.put(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, "5000");
        config.put(ConsumerConfig.REQUEST_TIMEOUT_MS_CONFIG, "4000");
        config.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "2000");
        if (settingsFile != null && !settingsFile.isBlank()) {
            try (Reader in = Files.newBufferedReader(Path.of(settingsFile))) {
                config.load(in);
            } catch (java.nio.file.NoSuchFileException e) {
                throw new IOException("The Kafka settings file " + settingsFile + " doesn't exist");
            }
        }
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers);
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        // Records we hadn't read yet may have expired; carry on from the oldest one left.
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        config.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, "false");
        try {
            return new KafkaConsumer<>(config, new ByteArrayDeserializer(), new ByteArrayDeserializer());
        } catch (org.apache.kafka.common.KafkaException e) {
            throw new IOException("Can't connect to Kafka: " + rootMessage(e));
        }
    }

    private static String rootMessage(Throwable e) {
        while (e.getCause() != null) e = e.getCause();
        return e.getMessage();
    }

    static List<TopicPartition> partitionsOf(KafkaConsumer<byte[], byte[]> consumer, String topic) throws IOException {
        var found = consumer.partitionsFor(topic);
        if (found == null || found.isEmpty()) throw new IOException("There's no topic called " + topic);
        return found.stream().map(p -> new TopicPartition(topic, p.partition())).sorted(Comparator.comparingInt(TopicPartition::partition)).toList();
    }

    @Override public Batch poll(boolean finish) throws IOException {
        try {
            assign();
            var unparsed = new long[1];
            long bytes = 0;
            // Stop fetching from partitions that are far ahead while the others catch up.
            consumer.resume(consumer.paused());
            consumer.pause(partitions.entrySet().stream().filter(e -> e.getValue().waiting.size() >= MAX_BUFFERED).map(Map.Entry::getKey).toList());
            var records = consumer.poll(WAIT);
            for (ConsumerRecord<byte[], byte[]> r : records) {
                if (r.value() == null) continue;
                bytes += r.value().length;
                Partition p = partitions.get(new TopicPartition(r.topic(), r.partition()));
                LogEvent e = event(r);
                if (e == null) { unparsed[0]++; continue; }
                p.waiting.add(new Pending(r.offset(), e));
                p.latest = Math.max(p.latest, e.at());
            }

            var ends = consumer.endOffsets(partitions.keySet());
            long watermark = Long.MAX_VALUE;
            boolean behind = false;
            for (var entry : partitions.entrySet()) {
                if (consumer.position(entry.getKey()) < ends.get(entry.getKey())) {
                    behind = true;
                    watermark = Math.min(watermark, entry.getValue().latest);
                }
            }
            var events = release(finish ? Long.MAX_VALUE : watermark);

            var checkpoints = new ArrayList<Checkpoint>();
            boolean holding = false;
            for (var entry : partitions.entrySet()) {
                var first = entry.getValue().waiting.peek();
                holding |= first != null;
                long next = first != null ? first.offset() : consumer.position(entry.getKey());
                checkpoints.add(new Checkpoint(String.valueOf(entry.getKey().partition()), topic, next, ""));
            }
            return new Batch(events, checkpoints, unparsed[0], behind && !records.isEmpty(), !behind && !holding, bytes);
        } catch (org.apache.kafka.common.errors.TimeoutException e) {
            throw new IOException("Kafka didn't answer in time. Check the server address and that it's running");
        } catch (org.apache.kafka.common.KafkaException e) {
            throw new IOException("Kafka: " + rootMessage(e));
        }
    }

    /** Takes held entries in time order, keeping each partition's own order. */
    private List<LogEvent> release(long watermark) {
        var out = new ArrayList<LogEvent>();
        var heads = new PriorityQueue<Partition>(Comparator.comparingLong(p -> p.waiting.peek().event().at()));
        partitions.values().stream().filter(p -> !p.waiting.isEmpty()).forEach(heads::add);
        while (!heads.isEmpty() && heads.peek().waiting.peek().event().at() <= watermark) {
            Partition p = heads.poll();
            out.add(p.waiting.poll().event());
            if (!p.waiting.isEmpty()) heads.add(p);
        }
        return out;
    }

    private void assign() throws IOException {
        long now = System.currentTimeMillis();
        if (!partitions.isEmpty() && now - refreshedAt < 30_000) return;
        var current = partitionsOf(consumer, topic);
        refreshedAt = now;
        var added = current.stream().filter(p -> !partitions.containsKey(p)).toList();
        if (added.isEmpty()) return;
        // Assigning again keeps the positions of partitions already assigned.
        consumer.assign(current);
        var beginnings = consumer.beginningOffsets(added);
        var ends = consumer.endOffsets(added);
        for (TopicPartition p : added) {
            Long resume = saved.get(p.partition());
            // A position past the end means the topic was recreated.
            long from = resume != null ? (resume <= ends.get(p) ? resume : beginnings.get(p))
                    : skipExisting ? ends.get(p) : beginnings.get(p);
            consumer.seek(p, from);
            partitions.put(p, new Partition());
        }
        // Partitions added later are new data, so they are read from the start.
        skipExisting = false;
    }

    /** Parses one record; lines after the first, such as a stack trace, stay with it. */
    private LogEvent event(ConsumerRecord<byte[], byte[]> r) {
        String value = new String(r.value(), StandardCharsets.UTF_8).stripTrailing();
        if (value.length() > 64 * 1024) value = value.substring(0, 64 * 1024);
        if (value.isBlank()) return null;
        int newline = value.indexOf('\n');
        String head = newline < 0 ? value : value.substring(0, newline).stripTrailing();
        long at = r.timestamp() > 0 ? r.timestamp() : System.currentTimeMillis();
        LogEvent e = format.parse(head, topic, at);
        if (e == null) return null;
        String rest = newline < 0 ? "" : value.substring(newline);
        return new LogEvent(e.at(), instance(r, e), e.text() + rest, e.raw() + rest, e.fields());
    }

    /** Which application instance wrote a record, since thread names are only unique within one. */
    private String instance(ConsumerRecord<byte[], byte[]> r, LogEvent e) {
        for (String name : List.of("instance", "host")) {
            Header h = r.headers().lastHeader(name);
            if (h != null && h.value() != null) return new String(h.value(), StandardCharsets.UTF_8);
        }
        return e.fields().getOrDefault("instance", e.fields().getOrDefault("host", topic));
    }

    /** The last few values on a topic, for showing how a format reads them. */
    public static List<String> tail(String brokers, String topic, String settingsFile, int count) throws IOException {
        try (var consumer = consumer(brokers, settingsFile)) {
            var all = partitionsOf(consumer, topic);
            consumer.assign(all);
            var ends = consumer.endOffsets(all);
            var beginnings = consumer.beginningOffsets(all);
            all.forEach(p -> consumer.seek(p, Math.max(beginnings.get(p), ends.get(p) - count)));
            var records = new ArrayList<ConsumerRecord<byte[], byte[]>>();
            long until = System.currentTimeMillis() + 3_000;
            while (System.currentTimeMillis() < until && all.stream().anyMatch(p -> consumer.position(p) < ends.get(p)))
                consumer.poll(WAIT).forEach(records::add);
            return records.stream().filter(r -> r.value() != null)
                    .sorted(Comparator.comparingLong(r -> r.timestamp()))
                    .map(r -> new String(r.value(), StandardCharsets.UTF_8).lines().findFirst().orElse(""))
                    .filter(l -> !l.isBlank()).toList().reversed().stream().limit(count).toList().reversed();
        } catch (org.apache.kafka.common.KafkaException e) {
            throw new IOException("Kafka: " + rootMessage(e));
        }
    }

    @Override public void close() {
        try {
            consumer.close(org.apache.kafka.clients.consumer.CloseOptions.timeout(Duration.ofSeconds(1)));
        } catch (RuntimeException ignored) {
            // nothing to save
        }
    }
}
