package io.github.watchmanla.engine;

import java.util.*;

/** What an engine produced since it was last drained. Written to storage together with read positions. */
public final class Results {
    public final List<Match> matches = new ArrayList<>();
    public final List<Flow> flows = new ArrayList<>();
    /** Open flows to save, or null values to delete, by key. */
    public final Map<String, OpenFlow> open = new LinkedHashMap<>();
    /** Lines that matched a pattern but had no value for the group-by field. */
    public long withoutKey;
}
