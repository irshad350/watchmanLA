package io.github.watchmanla.read;

import io.github.watchmanla.parse.LineFormat;
import io.github.watchmanla.parse.LogEvent;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/**
 * Follows every file matching a path. Files are tracked by inode, so a file that is renamed by log rotation
 * keeps its position and is read to its end before the reader lets go of it.
 */
public final class FileReader implements SourceReader {
    static final int CHUNK = 1 << 20;
    private static final int MAX_ENTRY = 64 * 1024;
    private static final int HEAD = 64;

    private final String path;
    private final LineFormat format;
    private final Map<String, Checkpoint> saved = new HashMap<>();
    private final Map<String, Tail> tails = new LinkedHashMap<>();
    private boolean skipExisting;

    /** @param skipExisting start at the end of files that exist now; files that appear later are read in full */
    public FileReader(String path, LineFormat format, List<Checkpoint> checkpoints, boolean skipExisting) {
        this.path = path;
        this.format = format;
        this.skipExisting = skipExisting;
        checkpoints.forEach(c -> saved.put(c.fileKey(), c));
    }

    @Override public Batch poll(boolean finish) throws IOException {
        discover();
        var events = new ArrayList<LogEvent>();
        long[] unparsed = {0};
        long bytes = 0;
        boolean more = false;
        for (var it = tails.values().iterator(); it.hasNext(); ) {
            Tail t = it.next();
            bytes += t.read(events, unparsed, finish || t.gone);
            boolean unread = t.pos < t.file.length() && t.progressed;
            more |= unread;
            if (t.gone && !unread) { t.close(); it.remove(); }
        }
        var checkpoints = new ArrayList<Checkpoint>();
        for (Tail t : tails.values()) checkpoints.add(t.checkpoint());
        return new Batch(events, checkpoints, unparsed[0], more, !more, bytes);
    }

    private void discover() throws IOException {
        var seen = new HashSet<String>();
        for (Path p : FilePaths.resolve(path)) {
            try {
                Object inode = Files.readAttributes(p, BasicFileAttributes.class).fileKey();
                String key = inode == null ? p.toString() : inode.toString();
                seen.add(key);
                if (!tails.containsKey(key)) tails.put(key, open(p, key));
            } catch (NoSuchFileException | java.io.FileNotFoundException e) {
                // Rotated away between listing and opening, or not readable: try again next poll.
            }
        }
        tails.forEach((k, t) -> t.gone = !seen.contains(k));
        saved.clear();
        skipExisting = false;
    }

    private Tail open(Path p, String key) throws IOException {
        var file = new RandomAccessFile(p.toFile(), "r");
        Checkpoint c = saved.get(key);
        if (c != null && c.offset() <= file.length() && c.head().equals(head(file, c.offset())))
            return new Tail(key, c.instance(), file, c.offset());
        return new Tail(key, p.toString(), file, skipExisting ? file.length() : 0);
    }

    private static String head(RandomAccessFile f, long offset) throws IOException {
        byte[] b = new byte[(int) Math.min(HEAD, offset)];
        f.seek(0);
        f.readFully(b);
        return HexFormat.of().formatHex(b);
    }

    @Override public void close() {
        tails.values().forEach(Tail::close);
        tails.clear();
    }

    private final class Tail {
        final String key, instance;
        final RandomAccessFile file;
        long pos;
        boolean gone, progressed;
        int idle;
        // The entry being assembled: more continuation lines may still arrive.
        LogEvent first;
        StringBuilder extra;
        long entryStart;

        Tail(String key, String instance, RandomAccessFile file, long pos) {
            this.key = key; this.instance = instance; this.file = file; this.pos = pos;
        }

        Checkpoint checkpoint() throws IOException {
            long safe = first == null ? pos : entryStart;
            return new Checkpoint(key, instance, safe, head(file, Math.min(safe, file.length())));
        }

        long read(List<LogEvent> out, long[] unparsed, boolean finish) throws IOException {
            if (file.length() < pos) { flush(out); pos = 0; } // truncated in place
            byte[] buf = new byte[(int) Math.min(CHUNK, file.length() - pos)];
            file.seek(pos);
            int n = buf.length == 0 ? 0 : Math.max(0, file.read(buf));
            boolean atEnd = pos + n >= file.length();
            int start = 0;
            for (int i = 0; i < n; i++) {
                if (buf[i] == '\n') {
                    line(buf, start, i, out, unparsed);
                    start = i + 1;
                }
            }
            // An unterminated last line is taken once nothing has been added to it for a few polls.
            idle = start > 0 ? 0 : idle + 1;
            if (start < n && ((atEnd && (finish || idle > 3)) || (start == 0 && n == CHUNK))) {
                line(buf, start, n, out, unparsed);
                start = n;
            }
            pos += start;
            progressed = start > 0;
            if (pos >= file.length() && (finish || idle > 0)) flush(out);
            return start;
        }

        private void line(byte[] buf, int from, int to, List<LogEvent> out, long[] unparsed) {
            int end = to > from && buf[to - 1] == '\r' ? to - 1 : to;
            String s = new String(buf, from, end - from, StandardCharsets.UTF_8);
            LogEvent e = s.isBlank() ? null : format.parse(s, instance, System.currentTimeMillis());
            if (e != null) {
                flush(out);
                if (!format.multiLine()) { out.add(e); return; }
                first = e;
                extra = new StringBuilder();
                entryStart = pos + from;
            } else if (first != null) {
                if (extra.length() + s.length() < MAX_ENTRY) extra.append('\n').append(s);
            } else if (!s.isBlank()) {
                unparsed[0]++;
            }
        }

        private void flush(List<LogEvent> out) {
            if (first == null) return;
            String more = extra.toString().stripTrailing();
            out.add(more.isEmpty() ? first
                    : new LogEvent(first.at(), instance, first.text() + more, first.raw() + more, first.fields()));
            first = null;
        }

        void close() {
            try { file.close(); } catch (IOException ignored) { /* nothing to save */ }
        }
    }
}
