package io.github.watchmanla;

import io.github.watchmanla.engine.*;
import io.github.watchmanla.read.*;
import io.github.watchmanla.store.Rows.*;
import io.github.watchmanla.store.Store;
import java.io.IOException;
import java.util.*;

/** Runs every enabled watch in the background and picks up configuration changes without a restart. */
public final class Watcher implements AutoCloseable {
    private static final int MAX_CHUNKS = 8;
    private static final long TEST_LIMIT = 64L << 20;

    private final Store store;
    private final Map<Long, Runner> runners = new HashMap<>();
    private final Thread thread = new Thread(this::loop, "watcher");
    private volatile boolean stopped;
    private long lastPurge;
    /** Watches that failed, and when to try them again, so a server that is down isn't hammered. */
    private final Map<Long, Long> retryAt = new HashMap<>();

    public Watcher(Store store) { this.store = store; }

    public void start() { thread.start(); }

    /** Applies a configuration change while no watch is part-way through a read. */
    public synchronized <T> T change(java.util.function.Supplier<T> change) {
        try {
            return change.get();
        } finally {
            // Runners hold parsed configuration; everything they need to resume is in the store.
            runners.values().forEach(Runner::close);
            runners.clear();
            retryAt.clear();
        }
    }

    private void loop() {
        while (!stopped) {
            boolean more = false;
            int pause = 1000;
            try {
                more = pollAll();
                pause = store.settings().pollMs();
            } catch (RuntimeException e) {
                System.err.println("Watcher error: " + e);
                pause = 5000;
            }
            if (more) continue;
            try { Thread.sleep(pause); } catch (InterruptedException e) { return; }
        }
    }

    /** Polls each watch once. Returns true when there is more to read right away. */
    synchronized boolean pollAll() {
        long now = System.currentTimeMillis();
        if (now - lastPurge > 3_600_000) {
            store.purge(store.settings().retentionDays());
            lastPurge = now;
        }
        boolean more = false;
        for (WatchRow w : store.watches()) {
            if (!w.enabled() || retryAt.getOrDefault(w.id(), 0L) > now) continue;
            try {
                Runner r = runners.get(w.id());
                if (r == null) runners.put(w.id(), r = new Runner(w));
                more |= r.poll();
            } catch (IOException | RuntimeException e) {
                // Drop the runner so the next attempt restarts from the last saved position.
                Runner broken = runners.remove(w.id());
                if (broken != null) broken.close();
                retryAt.put(w.id(), now + 5000);
                store.saveError(w.id(), String.valueOf(e.getMessage()));
                System.err.println("Watch '" + w.name() + "': " + e);
            }
        }
        return more;
    }

    @Override public void close() throws InterruptedException {
        stopped = true;
        thread.interrupt();
        thread.join(10_000);
        synchronized (this) {
            runners.values().forEach(Runner::close);
            runners.clear();
        }
    }

    private final class Runner {
        final WatchRow watch;
        final SourceReader reader;
        final Engine engine;
        private List<Checkpoint> lastSaved;
        private int quietPolls;
        private boolean started;

        Runner(WatchRow w) throws IOException {
            watch = w;
            SourceRow s = store.source(w.sourceId());
            started = store.counters(w.id()) != null;
            lastSaved = store.checkpoints(w.id());
            reader = Sources.open(s, lastSaved, !w.includeExisting() && !started);
            engine = Engine.of(w.name(), w.definition(), store.openFlows(w.id()));
        }

        boolean poll() throws IOException {
            for (int i = 0; i < MAX_CHUNKS; i++) {
                Batch b = reader.poll(false);
                b.events().forEach(engine::accept);
                quietPolls = b.caughtUp() ? quietPolls + 1 : 0;
                engine.tick(System.currentTimeMillis(), quietPolls > 1);
                Results r = engine.drain();
                boolean moved = !b.checkpoints().equals(lastSaved);
                if (!started || moved || b.unparsed() > 0 || !r.flows.isEmpty() || !r.matches.isEmpty() || !r.open.isEmpty()) {
                    store.save(watch, b, r, moved);
                    lastSaved = b.checkpoints();
                    started = true;
                }
                for (Flow f : r.flows)
                    if (f.status() == Flow.Status.INCOMPLETE && System.currentTimeMillis() - f.startedAt() < 3_600_000)
                        System.out.println("[" + watch.definition().severity() + "] " + watch.name() + " (" + f.key() + "): " + f.message());
                if (!b.more()) return false;
            }
            return true;
        }

        void close() { reader.close(); }
    }

    /** Outcome of trying a watch on existing logs without saving anything. */
    public record TestResult(long events, long unparsed, long withoutKey, boolean truncated, long completed, long incomplete,
                             int open, List<Flow> problems, long matches, List<Match> recentMatches) {}

    public static TestResult test(SourceRow source, String name, Watch w) throws IOException {
        long events = 0, unparsed = 0, withoutKey = 0, bytes = 0, completed = 0, incomplete = 0, matches = 0;
        var problems = new ArrayDeque<Flow>();
        var recent = new ArrayDeque<Match>();
        Engine engine = Engine.of(name, w, Map.of());
        long deadline = System.currentTimeMillis() + 30_000;
        try (var reader = Sources.open(source, List.of(), false)) {
            boolean more = true;
            while (more && bytes < TEST_LIMIT && System.currentTimeMillis() < deadline) {
                // Finishing early would split an entry that continues in the next chunk.
                Batch b = reader.poll(false);
                more = !b.caughtUp();
                if (!more) {
                    var all = new ArrayList<>(b.events());
                    Batch rest = reader.poll(true);
                    all.addAll(rest.events());
                    b = new Batch(all, rest.checkpoints(), b.unparsed() + rest.unparsed(), false, true, b.bytes() + rest.bytes());
                }
                b.events().forEach(engine::accept);
                engine.tick(System.currentTimeMillis(), false);
                Results r = engine.drain();
                events += b.events().size();
                unparsed += b.unparsed();
                bytes += b.bytes();
                withoutKey += r.withoutKey;
                for (Flow f : r.flows) {
                    if (f.status() == Flow.Status.COMPLETED) { completed++; continue; }
                    incomplete++;
                    problems.addFirst(f);
                    if (problems.size() > 10) problems.removeLast();
                }
                for (Match m : r.matches) {
                    matches++;
                    recent.addFirst(m);
                    if (recent.size() > 10) recent.removeLast();
                }
            }
            return new TestResult(events, unparsed, withoutKey, more, completed, incomplete, engine.openCount(),
                    List.copyOf(problems), matches, List.copyOf(recent));
        }
    }
}
