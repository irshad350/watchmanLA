package io.github.watchmanla.store;

import io.github.watchmanla.engine.*;
import io.github.watchmanla.read.Batch;
import io.github.watchmanla.read.Checkpoint;
import io.github.watchmanla.store.Rows.*;
import java.util.*;

/** Configuration, progress and results. */
public final class Store {
    /** Statistics look at this many of the latest results, which keeps pages fast on big histories. */
    public static final int SAMPLE = 5_000;
    private final Database db;

    public Store(Database db) { this.db = db; }

    // --- configuration ---

    private static final Database.Mapper<SourceRow> SOURCE =
            r -> new SourceRow(r.getLong("id"), r.getString("name"), SourceType.valueOf(r.getString("type")),
                    r.getString("path"), r.getString("format"), r.getString("brokers"), r.getString("settings_file"));
    private static final Database.Mapper<WatchRow> WATCH = r -> new WatchRow(r.getLong("id"), r.getString("name"),
            r.getLong("source_id"), r.getInt("enabled") == 1, r.getInt("include_existing") == 1, r.getInt("version"),
            Json.read(r.getString("definition"), Watch.class));

    public List<SourceRow> sources() { return db.list("SELECT * FROM wla_source ORDER BY name", SOURCE); }
    public SourceRow source(long id) { return found(db.one("SELECT * FROM wla_source WHERE id=?", SOURCE, id), "source"); }
    public List<WatchRow> watches() { return db.list("SELECT * FROM wla_watch ORDER BY name", WATCH); }
    public WatchRow watch(long id) { return found(db.one("SELECT * FROM wla_watch WHERE id=?", WATCH, id), "watch"); }

    private static <T> T found(T row, String what) {
        if (row == null) throw new NoSuchElementException("That " + what + " no longer exists");
        return row;
    }

    public long addSource(String name, String path, String format) { return addSource(SourceRow.file(name, path, format)); }

    public long addSource(SourceRow s) {
        return db.insert("INSERT INTO wla_source(name,path,format,type,brokers,settings_file) VALUES(?,?,?,?,?,?)",
                s.name(), s.path(), s.format(), s.type().name(), s.brokers(), s.settingsFile());
    }

    public void updateSource(long id, SourceRow s) {
        SourceRow old = source(id);
        boolean moved = old.type() != s.type() || !old.brokers().equals(s.brokers())
                || s.type() == SourceType.KAFKA && !old.path().equals(s.path());
        boolean changed = moved || !old.path().equals(s.path()) || !old.format().equals(s.format());
        db.tx(() -> {
            db.exec("UPDATE wla_source SET name=?, path=?, format=?, type=?, brokers=?, settings_file=? WHERE id=?",
                    s.name(), s.path(), s.format(), s.type().name(), s.brokers(), s.settingsFile(), id);
            String watches = " WHERE watch_id IN (SELECT id FROM wla_watch WHERE source_id=?)";
            if (changed) db.exec("DELETE FROM wla_open_flow" + watches, id);
            // Offsets from one cluster or topic mean nothing on another.
            if (moved) db.exec("DELETE FROM wla_checkpoint" + watches, id);
            return null;
        });
    }

    public void deleteSource(long id) {
        long used = db.one("SELECT count(*) FROM wla_watch WHERE source_id=?", r -> r.getLong(1), id);
        if (used > 0) throw new IllegalArgumentException("Delete the " + used + (used == 1 ? " watch" : " watches") + " using this source first");
        db.exec("DELETE FROM wla_source WHERE id=?", id);
    }

    public long addWatch(String name, long sourceId, boolean includeExisting, Watch w) {
        source(sourceId);
        return db.insert("INSERT INTO wla_watch(name,source_id,enabled,include_existing,definition) VALUES(?,?,1,?,?)",
                name, sourceId, includeExisting, Json.write(w));
    }

    public void updateWatch(long id, String name, long sourceId, Watch w) {
        source(sourceId);
        WatchRow old = watch(id);
        boolean moved = old.sourceId() != sourceId;
        boolean changed = moved || !old.definition().sameRules(w);
        db.tx(() -> {
            db.exec("UPDATE wla_watch SET name=?, source_id=?, version=version+?, definition=? WHERE id=?",
                    name, sourceId, changed ? 1 : 0, Json.write(w), id);
            if (changed) db.exec("DELETE FROM wla_open_flow WHERE watch_id=?", id);
            if (moved) db.exec("DELETE FROM wla_checkpoint WHERE watch_id=?", id);
            return null;
        });
    }

    public void enableWatch(long id, boolean enabled) { db.exec("UPDATE wla_watch SET enabled=? WHERE id=?", enabled, id); }
    public void deleteWatch(long id) { db.exec("DELETE FROM wla_watch WHERE id=?", id); }

    /** Forgets a watch's results and position so it reads its source again from the beginning. */
    public void resetWatch(long id) {
        db.tx(() -> {
            for (String t : List.of("flow", "match_event", "open_flow", "checkpoint", "watch_progress"))
                db.exec("DELETE FROM wla_" + t + " WHERE watch_id=?", id);
            db.exec("UPDATE wla_watch SET include_existing=1 WHERE id=?", id);
            return null;
        });
    }

    public Settings settings() {
        var m = new HashMap<String, String>();
        db.list("SELECT name,value FROM wla_setting", r -> m.put(r.getString(1), r.getString(2)));
        return new Settings(Integer.parseInt(m.getOrDefault("retentionDays", "30")), Integer.parseInt(m.getOrDefault("pollMs", "1000")));
    }

    public void saveSettings(Settings s) {
        db.tx(() -> {
            db.exec("DELETE FROM wla_setting");
            Map.of("retentionDays", s.retentionDays(), "pollMs", s.pollMs()).forEach((k, v) ->
                    db.exec("INSERT INTO wla_setting(name,value) VALUES(?,?)", k, v.toString()));
            return null;
        });
    }

    // --- progress ---

    public List<Checkpoint> checkpoints(long watchId) {
        return db.list("SELECT * FROM wla_checkpoint WHERE watch_id=?", r -> new Checkpoint(r.getString("file_key"),
                r.getString("instance"), r.getLong("position"), r.getString("head")), watchId);
    }

    public Map<String, OpenFlow> openFlows(long watchId) {
        var out = new LinkedHashMap<String, OpenFlow>();
        db.list("SELECT id,state FROM wla_open_flow WHERE watch_id=?",
                r -> out.put(r.getString(1), Json.read(r.getString(2), OpenFlow.class)), watchId);
        return out;
    }

    /** Null until the watch has read its source for the first time. */
    public Counters counters(long watchId) {
        return db.one("SELECT * FROM wla_watch_progress WHERE watch_id=?", r -> new Counters(r.getLong("events"),
                r.getLong("unparsed"), r.getLong("without_key"), r.getString("error")), watchId);
    }

    public void saveError(long watchId, String error) {
        // Only an existing row: creating one would mark a first read that never happened.
        db.exec("UPDATE wla_watch_progress SET error=? WHERE watch_id=?", error, watchId);
    }

    /** Stores results and read positions together, so a crash neither loses nor repeats anything. */
    public void save(WatchRow w, Batch batch, Results r, boolean positionsChanged) {
        long now = System.currentTimeMillis();
        db.tx(() -> {
            db.batch("INSERT INTO wla_flow(watch_id,version,instance,flow_key,status,reason,severity,started_at,duration_ms,"
                            + "last_step,missing_step,message,steps,fields,log_lines,dropped_lines,recorded_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    r.flows.stream().map(f -> new Object[]{w.id(), w.version(), f.instance(), f.key(), f.status().name(),
                            f.reason() == null ? null : f.reason().name(), w.definition().severity().name(), f.startedAt(),
                            f.durationMs(), f.lastStep(), f.missingStep(), f.message(), Json.write(f.steps()),
                            Json.write(f.fields()), Json.write(f.lines()), f.droppedLines(), now}).toList());
            db.batch("INSERT INTO wla_match_event(watch_id,version,instance,at,fields,line,recorded_at) VALUES(?,?,?,?,?,?,?)",
                    r.matches.stream().map(m -> new Object[]{w.id(), w.version(), m.instance(), m.at(),
                            Json.write(m.fields()), m.line(), now}).toList());
            db.batch("DELETE FROM wla_open_flow WHERE watch_id=? AND id_hash=?",
                    r.open.keySet().stream().map(id -> new Object[]{w.id(), Database.hash(id)}).toList());
            db.batch("INSERT INTO wla_open_flow(watch_id,id_hash,id,state) VALUES(?,?,?,?)",
                    r.open.entrySet().stream().filter(e -> e.getValue() != null).map(e ->
                            new Object[]{w.id(), Database.hash(e.getKey()), e.getKey(), Json.write(e.getValue())}).toList());
            if (positionsChanged) {
                db.exec("DELETE FROM wla_checkpoint WHERE watch_id=?", w.id());
                db.batch("INSERT INTO wla_checkpoint(watch_id,file_key,instance,position,head) VALUES(?,?,?,?,?)",
                        batch.checkpoints().stream().map(c -> new Object[]{w.id(), c.fileKey(), c.instance(), c.offset(), c.head()}).toList());
            }
            int updated = db.exec("UPDATE wla_watch_progress SET events=events+?, unparsed=unparsed+?, without_key=without_key+?, "
                    + "error=NULL WHERE watch_id=?", batch.events().size(), batch.unparsed(), r.withoutKey, w.id());
            if (updated == 0)
                db.exec("INSERT INTO wla_watch_progress(watch_id,events,unparsed,without_key) VALUES(?,?,?,?)",
                        w.id(), batch.events().size(), batch.unparsed(), r.withoutKey);
            return null;
        });
    }

    public int purge(int retentionDays) {
        long before = System.currentTimeMillis() - retentionDays * 86_400_000L;
        return db.exec("DELETE FROM wla_flow WHERE recorded_at<?", before) + db.exec("DELETE FROM wla_match_event WHERE recorded_at<?", before);
    }

    // --- results for the UI ---

    public Map<String, Object> overview() {
        var watches = new ArrayList<Map<String, Object>>();
        var sourceNames = new HashMap<Long, String>();
        sources().forEach(s -> sourceNames.put(s.id(), s.name()));
        for (WatchRow w : watches()) {
            var m = new LinkedHashMap<String, Object>();
            m.put("id", w.id());
            m.put("name", w.name());
            m.put("type", w.definition().type());
            m.put("source", sourceNames.get(w.sourceId()));
            m.put("enabled", w.enabled());
            m.put("severity", w.definition().severity());
            m.put("counters", counters(w.id()));
            m.putAll(totals(w));
            watches.add(m);
        }
        return Map.of("watches", watches, "problems", db.list(
                "SELECT f.*, w.name AS watch_name FROM wla_flow f JOIN wla_watch w ON w.id=f.watch_id AND w.version=f.version "
                        + "WHERE f.status='INCOMPLETE' ORDER BY f.started_at DESC, f.id DESC LIMIT 20",
                r -> { var f = flowSummary(r); f.put("watchName", r.getString("watch_name")); return f; }));
    }

    private Map<String, Object> totals(WatchRow w) {
        if (w.definition().type() == Watch.Type.MATCH)
            return db.one("SELECT count(*) n, max(at) last FROM wla_match_event WHERE watch_id=? AND version=?", r -> {
                var m = new LinkedHashMap<String, Object>();
                m.put("matches", r.getLong("n"));
                m.put("last", r.getObject("last"));
                return m;
            }, w.id(), w.version());
        return db.one("SELECT count(*) n, coalesce(sum(CASE WHEN status='COMPLETED' THEN 1 ELSE 0 END),0) ok, max(started_at) last, "
                + "(SELECT count(*) FROM wla_open_flow WHERE watch_id=?) in_progress FROM wla_flow WHERE watch_id=? AND version=?", r -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("completed", r.getLong("ok"));
            m.put("incomplete", r.getLong("n") - r.getLong("ok"));
            m.put("open", r.getLong("in_progress"));
            m.put("last", r.getObject("last"));
            return m;
        }, w.id(), w.id(), w.version());
    }

    public Map<String, Object> watchDetail(long id) {
        WatchRow w = watch(id);
        var m = new LinkedHashMap<String, Object>();
        m.put("watch", w);
        m.put("source", source(w.sourceId()));
        m.put("counters", counters(id));
        m.put("totals", totals(w));
        m.put("sample", SAMPLE);
        if (w.definition().type() == Watch.Type.SEQUENCE) m.putAll(sequenceStats(w));
        else m.putAll(matchStats(w));
        return m;
    }

    private Map<String, Object> sequenceStats(WatchRow w) {
        var labels = new ArrayList<String>();
        labels.add(w.definition().start());
        labels.addAll(w.definition().expected());
        long[] reached = new long[labels.size()];
        var gaps = new ArrayList<List<Long>>();
        labels.forEach(l -> gaps.add(new ArrayList<>()));
        var durations = new ArrayList<Long>();
        db.list("SELECT steps, duration_ms, status FROM wla_flow WHERE watch_id=? AND version=? ORDER BY started_at DESC LIMIT " + SAMPLE, r -> {
            Flow.Step[] steps = Json.read(r.getString(1), Flow.Step[].class);
            for (int i = 0; i < steps.length; i++) {
                int at = steps[i].index();
                reached[at]++;
                // Only time directly neighbouring steps, or a skipped step's time would be blamed on the next one.
                if (i > 0 && steps[i - 1].index() == at - 1) gaps.get(at).add(Math.max(0, steps[i].at() - steps[i - 1].at()));
            }
            if ("COMPLETED".equals(r.getString(3))) durations.add(r.getLong(2));
            return null;
        }, w.id(), w.version());
        var steps = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < reached.length; i++) {
            var s = new LinkedHashMap<String, Object>();
            s.put("label", labels.get(i));
            s.put("reached", reached[i]);
            s.put("p50", percentile(gaps.get(i), 50));
            s.put("p95", percentile(gaps.get(i), 95));
            steps.add(s);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("steps", steps);
        out.put("p50", percentile(durations, 50));
        out.put("p95", percentile(durations, 95));
        return out;
    }

    static Long percentile(List<Long> values, int p) {
        if (values.isEmpty()) return null;
        var sorted = values.stream().sorted().toList();
        return sorted.get(Math.max(0, (int) Math.ceil(p / 100.0 * sorted.size()) - 1));
    }

    private Map<String, Object> matchStats(WatchRow w) {
        var times = new ArrayList<Long>();
        var values = new TreeMap<String, Map<String, Long>>();
        db.list("SELECT at, fields FROM wla_match_event WHERE watch_id=? AND version=? ORDER BY at DESC LIMIT " + SAMPLE, r -> {
            times.add(r.getLong(1));
            Json.read(r.getString(2), Map.class).forEach((k, v) ->
                    values.computeIfAbsent((String) k, x -> new HashMap<>()).merge((String) v, 1L, Long::sum));
            return null;
        }, w.id(), w.version());
        var buckets = new ArrayList<Map<String, Object>>();
        long width = 0;
        if (!times.isEmpty()) {
            long first = Collections.min(times), last = Collections.max(times);
            for (long candidate : new long[]{1_000, 10_000, 60_000, 300_000, 900_000, 3_600_000, 21_600_000, 86_400_000, 604_800_000L}) {
                width = candidate;
                if ((last - first) / candidate < 48) break;
            }
            long from = first / width, n = Math.min(last / width - from + 1, 400);
            long[] counts = new long[(int) n];
            for (long t : times) counts[(int) Math.min(t / width - from, n - 1)]++;
            for (int i = 0; i < n; i++) buckets.add(Map.of("at", (from + i) * width, "count", counts[i]));
        }
        var top = new ArrayList<Map<String, Object>>();
        values.forEach((field, counts) -> top.add(Map.of("field", field, "distinct", counts.size(), "values",
                counts.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                        .limit(8).map(e -> Map.of("value", e.getKey(), "count", e.getValue())).toList())));
        return Map.of("buckets", buckets, "bucketMs", width, "top", top);
    }

    public List<Map<String, Object>> flows(long watchId, String status, String search, int limit, int offset) {
        WatchRow w = watch(watchId);
        var sql = new StringBuilder("SELECT * FROM wla_flow WHERE watch_id=? AND version=?");
        var args = new ArrayList<Object>(List.of(watchId, w.version()));
        if (status != null && !status.isBlank()) { sql.append(" AND status=?"); args.add(status); }
        if (search != null && !search.isBlank()) {
            sql.append(" AND (").append(db.contains("flow_key")).append(" OR ").append(db.contains("log_lines")).append(')');
            args.add(search.strip());
            String quoted = Json.write(search.strip()); // lines are stored as JSON, so escape the same way
            args.add(quoted.substring(1, quoted.length() - 1));
        }
        sql.append(" ORDER BY started_at DESC, id DESC LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return db.list(sql.toString(), Store::flowSummary, args.toArray());
    }

    private static Map<String, Object> flowSummary(java.sql.ResultSet r) throws java.sql.SQLException {
        var m = new LinkedHashMap<String, Object>();
        m.put("id", r.getLong("id"));
        m.put("watchId", r.getLong("watch_id"));
        m.put("key", r.getString("flow_key"));
        m.put("instance", r.getString("instance"));
        m.put("status", r.getString("status"));
        m.put("reason", r.getString("reason"));
        m.put("severity", r.getString("severity"));
        m.put("startedAt", r.getLong("started_at"));
        m.put("durationMs", r.getObject("duration_ms"));
        m.put("lastStep", r.getString("last_step"));
        m.put("missingStep", r.getString("missing_step"));
        m.put("message", r.getString("message"));
        return m;
    }

    public Map<String, Object> flow(long id) {
        return found(db.one("SELECT f.*, w.name AS watch_name, w.definition, w.version AS current FROM wla_flow f JOIN wla_watch w ON w.id=f.watch_id WHERE f.id=?", r -> {
            var m = flowSummary(r);
            m.put("watchName", r.getString("watch_name"));
            m.put("steps", Json.read(r.getString("steps"), Flow.Step[].class));
            m.put("fields", Json.read(r.getString("fields"), Map.class));
            m.put("lines", Json.read(r.getString("log_lines"), List.class));
            m.put("droppedLines", r.getInt("dropped_lines"));
            if (r.getInt("version") == r.getInt("current")) {
                Watch w = Json.read(r.getString("definition"), Watch.class);
                var labels = new ArrayList<String>();
                labels.add(w.start());
                labels.addAll(w.expected());
                m.put("labels", labels);
            }
            return m;
        }, id), "flow");
    }

    public List<Map<String, Object>> matches(long watchId, String search, int limit, int offset) {
        WatchRow w = watch(watchId);
        String q = search == null ? "" : search.strip();
        return db.list("SELECT * FROM wla_match_event WHERE watch_id=? AND version=? AND (?='' OR " + db.contains("line") + ") "
                + "ORDER BY at DESC, id DESC LIMIT ? OFFSET ?", r -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("id", r.getLong("id"));
            m.put("at", r.getLong("at"));
            m.put("instance", r.getString("instance"));
            m.put("fields", Json.read(r.getString("fields"), Map.class));
            m.put("line", r.getString("line"));
            return m;
        }, watchId, w.version(), q, q, limit, offset);
    }
}
