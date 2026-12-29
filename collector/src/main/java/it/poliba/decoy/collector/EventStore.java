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
        row.ifPresent(r -> {
            chain.append(r.seq(), r.canonical());
            if (sessionId != null) {
                advance(sessionId, text(e, "event_type"), payload == null ? null : text(payload, "state"), ts);
            }
        });
        return row.isPresent();
    }

    /**
     * Stato della sessione (RF24): connessione, autenticazione, sessione attiva, poi chiusura o timeout.
     * Le righe di una sessione arrivano dallo stesso file, quindi in ordine.
     */
    private void advance(String sessionId, String eventType, String state, OffsetDateTime ts) {
        String next = switch (eventType) {
            case "login_success", "honeytoken_used" -> "autenticazione";
            case "ssh_session_state" -> switch (state == null ? "" : state) {
                case "aperta" -> "sessione attiva";
                case "terminata" -> "chiusura";
                case "timeout" -> "timeout";
                default -> null;
            };
            default -> null;
        };
        if (next == null) {
            return;
        }
        boolean ended = next.equals("chiusura") || next.equals("timeout");
        db.sql("UPDATE sessions SET state_ = ?, ended_at = CASE WHEN ? THEN ?::timestamptz END WHERE session_id = ?")
                .params(next, ended, ts, sessionId).update();
    }

    private record Inserted(long seq, String canonical) {
    }

    /** Ultimo evento ricevuto dalla trappola. */
    public void touch(String trapId) {
        db.sql("UPDATE traps SET last_seen = now() WHERE trap_id = ?").param(trapId).update();
    }

    /** Dalla trappola è arrivata almeno una riga, anche se non è un evento: è accesa e la raccolta funziona. */
    public void signal(String trapId) {
        db.sql("UPDATE traps SET last_signal = now(), status = 'running' WHERE trap_id = ?").param(trapId).update();
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }
}
