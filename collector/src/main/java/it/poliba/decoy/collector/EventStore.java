package it.poliba.decoy.collector;

import it.poliba.decoy.collector.integrity.EventChain;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Salva un evento comune (già validato) nel database eventi.
 *
 * <p>Corrispondenza dei campi: timestamp -> timestamp_, payload -> details,
 * honeytoken.token_id -> honeytoken_id; gli altri hanno lo stesso nome. È la stessa di
 * tests/collector/inserisci-evento.sql. Ogni evento si aggancia alla catena d'integrità (RS6).
 */
@Component
public class EventStore {

    private final JdbcClient db;

    private final EventChain chain;

    public EventStore(JdbcClient db, EventChain chain) {
        this.db = db;
        this.chain = chain;
    }

    /** true se l'evento è nuovo, false se un evento con lo stesso event_id c'era già. */
    @Transactional
    public boolean insert(JsonNode e) {
        chain.lock(); // prima dell'INSERT: l'ordine di seq deve essere quello della catena
        String sessionId = text(e, "session_id");
        OffsetDateTime ts = OffsetDateTime.parse(e.get("timestamp").asString());
        JsonNode fp = e.get("fingerprint");
        if (sessionId != null) {
            db.sql("""
                    INSERT INTO sessions(session_id, trap_id, source_ip, ssh_banner, user_agent, state_, started_at)
                    VALUES (?, ?, ?, ?, ?, 'connessione', ?)
                    ON CONFLICT (session_id) DO NOTHING""")
                    .params(sessionId, text(e, "trap_id"), text(e, "source_ip"),
                            fp == null ? null : text(fp, "ssh_banner"),
                            fp == null ? null : text(fp, "user_agent"), ts)
                    .update();
        }
        JsonNode ht = e.get("honeytoken");
        JsonNode payload = e.get("payload");
        Optional<Inserted> row = db.sql("""
                INSERT INTO events(event_id, timestamp_, trap_id, trap_type, event_type, source_ip, session_id,
                                   honeytoken_id, chain_run_id, mitre_technique, fingerprint, details)
                VALUES (?::uuid, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb)
                ON CONFLICT (event_id) DO NOTHING RETURNING seq, """ + EventChain.CANONICAL)
                .params(text(e, "event_id"), ts, text(e, "trap_id"), text(e, "trap_type"),
                        text(e, "event_type"), text(e, "source_ip"), sessionId,
                        ht == null || ht.isNull() ? null : text(ht, "token_id"),
                        text(e, "chain_run_id"), text(e, "mitre_technique"),
                        fp == null || fp.isNull() ? null : fp.toString(),
                        payload == null || payload.isNull() ? "{}" : payload.toString())
                .query((rs, i) -> new Inserted(rs.getLong(1), rs.getString(2))).optional();
        row.ifPresent(r -> chain.append(r.seq(), r.canonical()));
        return row.isPresent();
    }

    private record Inserted(long seq, String canonical) {
    }

    /** Ultimo evento ricevuto dalla trappola: dice che la sorgente è viva. */
    public void touch(String trapId) {
        db.sql("UPDATE traps SET last_seen = now(), status = 'running' WHERE trap_id = ?").param(trapId).update();
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }
}
