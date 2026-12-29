package it.poliba.decoy.webpanel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EventLogTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-11-25T14:00:00Z"), ZoneOffset.UTC);

    @TempDir Path dir;

    private List<JsonNode> lines(Path file) throws Exception {
        return Files.readAllLines(file).stream().map(JSON::readTree).toList();
    }

    @Test
    void oneJsonObjectPerLineWithCommonFields() throws Exception {
        EventLog log = new EventLog(dir.resolve("events.jsonl"), "web-panel", CLOCK);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("username", "admin");
        log.write(TrapEvent.LOGIN_FAILED, "172.19.0.5", d);
        log.write(TrapEvent.SEARCH, "172.19.0.5", Map.of("q", "Rossi"));

        List<JsonNode> ev = lines(dir.resolve("events.jsonl"));
        assertEquals(2, ev.size());
        JsonNode e = ev.get(0);
        assertEquals("2026-11-25T14:00:00Z", e.get("ts").asString());
        assertEquals("web-panel", e.get("trap").asString());
        assertEquals("web.login.failed", e.get("type").asString());
        assertEquals("172.19.0.5", e.get("src_ip").asString());
        assertEquals("admin", e.get("details").get("username").asString());
        assertEquals("web.search", ev.get(1).get("type").asString());
    }

    @Test
    void newlinesInAttackerInputCannotForgeExtraEvents() throws Exception {
        EventLog log = new EventLog(dir.resolve("events.jsonl"), "web-panel", CLOCK);
        log.write(TrapEvent.SEARCH, "10.0.0.1",
                Map.of("q", "x\n{\"type\":\"web.login.success\"}"));
        assertEquals(1, Files.readAllLines(dir.resolve("events.jsonl")).size());
    }

    @Test
    void hugeValuesAreTruncated() throws Exception {
        EventLog log = new EventLog(dir.resolve("events.jsonl"), "web-panel", CLOCK);
        log.write(TrapEvent.SEARCH, "10.0.0.1", Map.of("q", "A".repeat(100_000)));
        JsonNode e = lines(dir.resolve("events.jsonl")).get(0);
        String q = e.get("details").get("q").asString();
        assertTrue(q.length() <= EventLog.MAX_VALUE_CHARS + 20, "lunghezza " + q.length());
        assertTrue(e.get("details").get("q_truncated").asBoolean());
    }

    @Test
    void createsMissingDirectory() throws Exception {
        Path file = dir.resolve("sub/dir/events.jsonl");
        new EventLog(file, "web-panel", CLOCK).write(TrapEvent.LOGOUT, "1.2.3.4", Map.of());
        assertEquals(1, Files.readAllLines(file).size());
    }

    @Test
    void userAgentIsRecordedAndTruncatedButOmittedWhenMissing() throws Exception {
        EventLog log = new EventLog(dir.resolve("events.jsonl"), "web-panel", CLOCK);
        log.write(TrapEvent.SEARCH, "10.0.0.1", "B".repeat(10_000), Map.of("q", "x"));
        log.write(TrapEvent.SEARCH, "10.0.0.1", null, Map.of("q", "y"));
        List<JsonNode> ev = lines(dir.resolve("events.jsonl"));
        assertEquals(EventLog.MAX_VALUE_CHARS, ev.get(0).get("user_agent").asString().length());
        assertTrue(ev.get(0).get("user_agent_truncated").asBoolean());
        assertTrue(ev.get(1).get("user_agent") == null, "senza User-Agent il campo non c'è");
    }

    @Test
    void segnaleDiVitaSenzaIndirizzo() throws Exception {
        new EventLog(dir.resolve("events.jsonl"), "web-panel", CLOCK).heartbeat();
        JsonNode e = lines(dir.resolve("events.jsonl")).get(0);
        assertEquals("web.heartbeat", e.get("type").asString());
        assertEquals(null, e.get("src_ip"));
    }
}
