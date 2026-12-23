package it.poliba.decoy.collector.correlation;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Correlazione tra esche (RF11): riunisce in un allarme gli eventi dello stesso percorso.
 *
 * <p>Regole, in quest'ordine, per ogni evento non ancora esaminato (in ordine di tempo):
 * <ol>
 *   <li><b>stessa sessione</b>: un evento di una sessione (SSH, database) che ha già un allarme
 *       entra in quell'allarme;
 *   <li><b>ponte dell'honeytoken</b>: l'uso di HT-k si lega a chi è passato, poco prima, dall'esca
 *       dove HT-k era nascosto (posizione nel catalogo). Non dipende dall'IP: chi entra
 *       nell'esca SSH, legge backup.conf e usa HT-03 DALL'esca, arriva al database con l'IP
 *       dell'esca, ma l'uso finisce nell'allarme di chi era nell'esca SSH;
 *   <li><b>stessa origine, senza pause</b>: un evento dallo stesso IP di un allarme, con meno di
 *       {@code idle} dall'ultimo evento, ne fa parte;
 *   <li><b>apertura</b>: un allarme nuovo lo apre solo un evento d'attacco (SQL injection, path
 *       traversal, uso di honeytoken) o una raffica (almeno {@code burstCount} login falliti, o
 *       pagine inesistenti, dallo stesso IP in {@code burstWindow}). L'allarme prende anche gli
 *       eventi precedenti dello stesso IP rimasti senza allarme nella stessa finestra di
 *       {@code idle} (la ricognizione che ha preceduto l'attacco).
 * </ol>
 * Un login riuscito o una pagina vista, da soli, non aprono allarmi: la navigazione normale non
 * ne genera (RNF6). {@code chain_run_id} NON viene usato: è un identificativo dell'orchestratore,
 * serve solo per confrontare atteso e rilevato. Stessi eventi, stesso risultato.
 */
@Service
public class CorrelationService {

    private static final Logger LOG = LoggerFactory.getLogger(CorrelationService.class);
    private static final Set<String> ATTACK_TYPES = Set.of("sql_injection", "path_traversal", "honeytoken_used");

    private final JdbcClient db;
    private final CorrelationProperties props;
    private final Clock clock;

    public CorrelationService(JdbcClient db, CorrelationProperties props, Clock clock) {
        this.db = db;
        this.props = props;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${decoy.correlation.every:PT2S}")
    public void scheduled() {
        if (props.enabled()) {
            correlate(clock.instant());
        }
    }

    /** Esamina gli eventi arrivati fino a {@code now - settle}; restituisce quanti ne ha esaminati. */
    @Transactional
    public synchronized int correlate(Instant now) {
        List<Ev> todo = db.sql("""
                SELECT event_id, timestamp_, trap_id, event_type, source_ip, session_id, honeytoken_id
                FROM events WHERE NOT correlated AND timestamp_ <= ? ORDER BY timestamp_, seq""")
                .param(Timestamp.from(now.minus(props.settle())))
                .query((rs, i) -> new Ev(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(),
                        rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7)))
                .list();
        Set<UUID> touched = new LinkedHashSet<>();
        for (Ev e : todo) {
            Optional<UUID> already = alarmOf(e.id());
            UUID alarm = already.orElseGet(() -> decide(e));
            if (alarm != null) {
                if (already.isEmpty()) {
                    attach(e.id(), alarm);
                }
                touched.add(alarm);
                refresh(alarm); // le regole successive leggono last_event_at aggiornato
            }
            db.sql("UPDATE events SET correlated = true WHERE event_id = ?").param(e.id()).update();
        }
        if (!touched.isEmpty()) {
            LOG.info("correlazione: {} eventi esaminati, allarmi aggiornati {}", todo.size(), touched);
        }
        return todo.size();
    }

    private UUID decide(Ev e) {
        if (e.session() != null) {
            Optional<UUID> s = db.sql("SELECT alarm_id FROM events WHERE session_id = ? AND alarm_id IS NOT NULL LIMIT 1")
                    .param(e.session()).query(UUID.class).optional();
            if (s.isPresent()) {
                return s.get();
            }
        }
        if (e.honeytoken() != null) {
            return honeytokenBridge(e);
        }
        Optional<UUID> open = openAlarmFor(e.ip(), e.ts());
        if (open.isPresent()) {
            return open.get();
        }
        if (ATTACK_TYPES.contains(e.type()) || isBurst(e)) {
            return openAlarm(e.ip(), e.ts(), e.type());
        }
        return null;
    }

    /**
     * Uso di un honeytoken: chi è passato poco prima dall'esca dove era nascosto? Si preferisce
     * un passaggio dallo stesso IP (uso diretto), poi il più recente (uso dall'esca: pivot).
     */
    private UUID honeytokenBridge(Ev e) {
        Optional<String> place = db.sql("SELECT split_part(placed_in, ':', 1) FROM honeytokens WHERE honeytoken_id = ?")
                .param(e.honeytoken()).query(String.class).optional();
        if (place.isPresent()) {
            Optional<Ev> visit = db.sql("""
                    SELECT event_id, timestamp_, trap_id, event_type, source_ip, session_id, honeytoken_id
                    FROM events WHERE trap_id = ? AND timestamp_ BETWEEN ? AND ?
                    ORDER BY (source_ip = ?) DESC, timestamp_ DESC, seq DESC LIMIT 1""")
                    .params(place.get(), Timestamp.from(e.ts().minus(props.idle())), Timestamp.from(e.ts()), e.ip())
                    .query((rs, i) -> new Ev(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(),
                            rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7)))
                    .optional();
            if (visit.isPresent()) {
                Ev v = visit.get();
                Optional<UUID> a = alarmOf(v.id());
                if (a.isPresent()) {
                    return a.get();
                }
                Optional<UUID> open = openAlarmFor(v.ip(), v.ts());
                if (open.isPresent()) {
                    return open.get();
                }
                // il passaggio dall'esca non aveva ancora un allarme: l'uso del token lo apre, con
                // origine nell'indirizzo di chi è passato dall'esca e il suo percorso fin lì
                UUID alarm = openAlarm(v.ip(), e.ts(), e.type());
                if (v.session() != null) {
                    db.sql("UPDATE events SET alarm_id = ? WHERE session_id = ? AND alarm_id IS NULL")
                            .params(alarm, v.session()).update();
                }
                return alarm;
            }
        }
        Optional<UUID> open = openAlarmFor(e.ip(), e.ts());
        return open.orElseGet(() -> openAlarm(e.ip(), e.ts(), e.type()));
    }

    /** Allarme dello stesso IP con l'ultimo evento a meno di {@code idle}. */
    private Optional<UUID> openAlarmFor(String ip, Instant ts) {
        return db.sql("""
                SELECT alarm_id FROM alarms WHERE attacker_ip = ? AND last_event_at BETWEEN ? AND ?
                ORDER BY last_event_at DESC LIMIT 1""")
                .params(ip, Timestamp.from(ts.minus(props.idle())), Timestamp.from(ts.plus(props.idle())))
                .query(UUID.class).optional();
    }

    /** Almeno burstCount login falliti (o accessi negati), o pagine inesistenti, in burstWindow. */
    private boolean isBurst(Ev e) {
        String family = switch (e.type()) {
            case "login_attempt", "auth_denied" -> "'login_attempt','auth_denied'";
            case "recon_404" -> "'recon_404'";
            default -> null;
        };
        if (family == null) {
            return false;
        }
        long n = db.sql("SELECT count(*) FROM events WHERE source_ip = ? AND event_type IN (" + family
                        + ") AND timestamp_ BETWEEN ? AND ?")
                .params(e.ip(), Timestamp.from(e.ts().minus(props.burstWindow())), Timestamp.from(e.ts()))
                .query(Long.class).single();
        return n >= props.burstCount();
    }

    /** Apre un allarme e ci mette gli eventi dello stesso IP rimasti senza allarme nella finestra. */
    private UUID openAlarm(String ip, Instant ts, String openedBy) {
        UUID alarm = UUID.randomUUID();
        db.sql("INSERT INTO alarms(alarm_id, attacker_ip, opened_by, first_event_at, last_event_at, path_, techniques, traps) "
                        + "VALUES (?, ?, ?, ?, ?, '[]', '[]', '[]')")
                .params(alarm, ip, openedBy, Timestamp.from(ts), Timestamp.from(ts)).update();
        db.sql("UPDATE events SET alarm_id = ? WHERE alarm_id IS NULL AND source_ip = ? AND timestamp_ BETWEEN ? AND ?")
                .params(alarm, ip, Timestamp.from(ts.minus(props.idle())), Timestamp.from(ts)).update();
        LOG.info("allarme aperto {} da {} ({})", alarm, ip, openedBy);
        return alarm;
    }

    private Optional<UUID> alarmOf(UUID eventId) {
        return db.sql("SELECT alarm_id FROM events WHERE event_id = ? AND alarm_id IS NOT NULL")
                .param(eventId).query(UUID.class).optional();
    }

    private void attach(UUID eventId, UUID alarm) {
        db.sql("UPDATE events SET alarm_id = ? WHERE event_id = ?").params(alarm, eventId).update();
    }

    /** Percorso ordinato, esche toccate, tecniche e intervallo ricalcolati dagli eventi. */
    private void refresh(UUID alarm) {
        db.sql("""
                UPDATE alarms a SET
                  path_ = x.path, traps = x.traps, techniques = x.techniques,
                  first_event_at = x.first_at, last_event_at = x.last_at
                FROM (
                  SELECT
                    jsonb_agg(jsonb_build_object('event_id', e.event_id, 'timestamp', e.timestamp_,
                        'trap_id', e.trap_id, 'event_type', e.event_type, 'source_ip', e.source_ip,
                        'honeytoken_id', e.honeytoken_id) ORDER BY e.timestamp_, e.seq) AS path,
                    (SELECT jsonb_agg(t.trap_id ORDER BY t.first_at) FROM (
                        SELECT trap_id, min(timestamp_) AS first_at FROM events
                        WHERE alarm_id = ? GROUP BY trap_id) t) AS traps,
                    COALESCE((SELECT jsonb_agg(DISTINCT m.mitre_technique) FROM events m
                        WHERE m.alarm_id = ? AND m.mitre_technique IS NOT NULL), '[]') AS techniques,
                    min(e.timestamp_) AS first_at, max(e.timestamp_) AS last_at
                  FROM events e WHERE e.alarm_id = ?
                ) x
                WHERE a.alarm_id = ?""")
                .params(alarm, alarm, alarm, alarm).update();
    }

    private record Ev(UUID id, Instant ts, String trap, String type, String ip, String session, String honeytoken) {
    }
}
