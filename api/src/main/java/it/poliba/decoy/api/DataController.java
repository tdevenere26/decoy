package it.poliba.decoy.api;

import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Lettura del database eventi (collector/db/01_schema.sql). Solo SELECT. */
@RestController
@RequestMapping("/api")
public class DataController {
    static final String EVENT_COLUMNS = """
            seq AS "seq", event_id::text AS "eventId", timestamp_ AS "timestamp", trap_id AS "trapId",
            event_type AS "eventType", source_ip AS "sourceIp", session_id AS "sessionId",
            honeytoken_id AS "honeytokenId", mitre_technique AS "mitreTechnique",
            details->>'recording' AS "recording", details::text AS "details"
            """;

    static final String ALARMS = """
            SELECT alarm_id::text AS "alarmId", created_at AS "createdAt", attacker_ip AS "attackerIp",
                   path_::text AS "path", techniques::text AS "techniques"
            FROM alarms ORDER BY created_at DESC LIMIT 100""";

    private final JdbcClient db;

    public DataController(JdbcClient db) {
        this.db = db;
   }

    private List<Map<String, Object>> rows(String sql) {
        return db.sql(sql).query().listOfRows();
    }

    /** Filtri facoltativi: since (data ISO-8601), trap (id della trappola), limit (1-500). */
    @GetMapping("/events")
    public List<Map<String, Object>> events(@RequestParam(required = false) String since,
            @RequestParam(required = false) String trap, @RequestParam(defaultValue = "200") int limit) {
        if (since != null) {
            try {
                OffsetDateTime.parse(since);
            } catch (DateTimeParseException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
        }
        return db.sql("SELECT " + EVENT_COLUMNS + """
                 FROM events
                WHERE (CAST(:since AS timestamptz) IS NULL OR timestamp_ >= CAST(:since AS timestamptz))
                  AND (CAST(:trap AS text) IS NULL OR trap_id = :trap)
                ORDER BY seq DESC LIMIT :limit""")
                .param("since", since, Types.VARCHAR)
                .param("trap", trap, Types.VARCHAR)
                .param("limit", Math.clamp(limit, 1, 500))
                .query().listOfRows();
    }

 /** Un allarme con il percorso e gli eventi collegati. */
    @GetMapping("/alarms/{id}")
    public Map<String, Object> alarm(@PathVariable UUID id) {
        var found = db.sql("""
                SELECT alarm_id::text AS "alarmId", created_at AS "createdAt", attacker_ip AS "attackerIp",
                       path_::text AS "path", techniques::text AS "techniques"
                FROM alarms WHERE alarm_id = ?""").param(id).query().listOfRows();
        if (found.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        Map<String, Object> result = new LinkedHashMap<>(found.get(0));
        result.put("events", db.sql("SELECT " + EVENT_COLUMNS + " FROM events WHERE alarm_id = ? ORDER BY timestamp_")
                .param(id).query().listOfRows());
        return result;
    }

    @GetMapping("/alarms")
    public List<Map<String, Object>> alarms() {
        return rows(ALARMS);
    }

    @GetMapping("/traps")
    public List<Map<String, Object>> traps() {
        return rows("""
                SELECT trap_id AS "trapId", trap_type AS "trapType", status AS "status",
                       last_seen AS "lastSeen" FROM traps ORDER BY trap_id""");
    }

    /** Il valore del token non viene mai letto. */
    @GetMapping("/tokens")
    public List<Map<String, Object>> tokens() {
        return rows("""
                SELECT honeytoken_id AS "tokenId", type AS "type", placed_in AS "placedIn",
                       revoked AS "revoked" FROM honeytokens ORDER BY honeytoken_id""");
    }

    /**
     * Riepilogo per trappola (RF32): numero di interazioni e le tecniche ATT&CK più osservate (al
     * massimo tre, dalla più frequente), calcolati dagli eventi già raccolti.
     */
    @GetMapping("/stats")
    public List<Map<String, Object>> stats() {
        return rows("""
                SELECT t.trap_id AS "trapId", t.trap_type AS "trapType",
                       (SELECT count(*) FROM events e WHERE e.trap_id = t.trap_id) AS "interactions",
                       (SELECT coalesce(string_agg(x.mitre_technique, ', ' ORDER BY x.n DESC, x.mitre_technique), '')
                          FROM (SELECT mitre_technique, count(*) AS n FROM events
                                 WHERE trap_id = t.trap_id AND mitre_technique IS NOT NULL
                                 GROUP BY mitre_technique ORDER BY n DESC, mitre_technique LIMIT 3) x
                       ) AS "topTechniques"
                FROM traps t ORDER BY t.trap_id""");
    }

    @GetMapping("/sessions")
    public List<Map<String, Object>> sessions() {
        return rows("""
                SELECT session_id AS "sessionId", trap_id AS "trapId", source_ip AS "sourceIp",
                       state_ AS "state", started_at AS "startedAt"
                FROM sessions ORDER BY started_at DESC LIMIT 100""");
    }
}
