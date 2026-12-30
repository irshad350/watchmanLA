package io.github.watchmanla.engine;

import java.util.Map;

public record Match(String instance, long at, Map<String, String> fields, String line) {}
