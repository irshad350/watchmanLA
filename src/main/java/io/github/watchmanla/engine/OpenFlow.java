package io.github.watchmanla.engine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A flow that has started and not finished. Saved as JSON so it survives a restart. */
public final class OpenFlow {
    public String instance;
    public String key;
    public long startedAt;
    public long lastAt;
    /** Wall-clock time the start was read, for timing out flows when no newer log lines arrive. */
    public long seenAt;
    /** Index of the next expected step. */
    public int next;
    public List<Flow.Step> steps = new ArrayList<>();
    public Map<String, String> fields = new LinkedHashMap<>();
    public List<String> lines = new ArrayList<>();
    public int droppedLines;
}
