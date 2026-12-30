package io.github.watchmanla;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.watchmanla.engine.Watch;
import io.github.watchmanla.store.*;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** The scenarios in {@code evidence/scenarios.json}, against the dummy logs beside it. */
class ScenarioTest {
    @TempDir Path dir;

    static Stream<Arguments> scenarios() throws Exception {
        var out = new ArrayList<Arguments>();
        for (JsonNode s : Json.MAPPER.readTree(Path.of("evidence/scenarios.json").toFile()))
            out.add(Arguments.of(s.get("id").asText() + " " + s.get("title").asText(), s));
        return out.stream();
    }

    @ParameterizedTest(name = "{0}") @MethodSource("scenarios")
    void scenario(String name, JsonNode s) throws Exception {
        TestDatabase.clear();
        try (var db = TestDatabase.open(dir); var watcher = new Watcher(new Store(db))) {
            var store = new Store(db);
            long source = store.addSource("s", Path.of("evidence", s.get("path").asText()).toString(), s.get("format").asText());
            Watch watch = Json.MAPPER.treeToValue(s.get("watch"), Watch.class).validated();
            long id = store.addWatch("w", source, true, watch);
            for (int i = 0; i < 5; i++) while (watcher.pollAll()) { }

            JsonNode expect = s.get("expect");
            var flows = watch.type() == Watch.Type.SEQUENCE ? store.flows(id, null, null, 100, 0) : List.<Map<String, Object>>of();
            var incomplete = flows.stream().filter(f -> f.get("status").equals("INCOMPLETE")).toList();
            if (expect.has("completed")) assertEquals(expect.get("completed").asInt(), flows.size() - incomplete.size(), "completed");
            if (expect.has("incomplete")) assertEquals(expect.get("incomplete").asInt(), incomplete.size(), "incomplete");
            if (expect.has("reasons")) assertEquals(strings(expect.get("reasons")), incomplete.stream().map(f -> (String) f.get("reason")).toList());
            if (expect.has("messages")) assertEquals(strings(expect.get("messages")), incomplete.stream().map(f -> (String) f.get("message")).toList());
            if (expect.has("events")) assertEquals(expect.get("events").asLong(), store.counters(id).events(), "events");
            if (expect.has("unparsed")) assertEquals(expect.get("unparsed").asLong(), store.counters(id).unparsed(), "unparsed");
            if (expect.has("lineContains")) assertTrue(store.flow((long) flows.getFirst().get("id")).get("lines").toString()
                    .contains(expect.get("lineContains").asText()));
            if (expect.has("matches")) assertEquals(expect.get("matches").asInt(), store.matches(id, null, 100, 0).size());
            if (expect.has("top")) {
                var top = Json.MAPPER.valueToTree(store.watchDetail(id).get("top"));
                for (var want : expect.get("top").properties()) {
                    var field = top.valueStream().filter(t -> t.get("field").asText().equals(want.getKey())).findFirst().orElseThrow();
                    assertEquals(want.getValue().asText(), field.get("values").get(0).get("value").asText(), want.getKey());
                }
            }
        }
    }

    static List<String> strings(JsonNode array) { return array.valueStream().map(JsonNode::asText).toList(); }
}
