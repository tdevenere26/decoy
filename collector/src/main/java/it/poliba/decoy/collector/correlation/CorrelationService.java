package it.poliba.decoy.collector.correlation;

import it.poliba.decoy.collector.HoneytokenReads;
import java.sql.ResultSet;
import java.sql.SQLException;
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
 *   <li><b>uso di un honeytoken</b>: l'uso di HT-k si lega a chi, poco prima, lo ha letto; se
 *       nessuna lettura è nota, alla sua sessione o all'unico indirizzo passato dall'esca dove era
 *       nascosto (vedi {@link #honeytokenBridge}). Non dipende dall'IP: chi entra nell'esca SSH,
 *       legge backup.conf e usa HT-03 DALL'esca, arriva al database con l'IP dell'esca, ma l'uso
 *       finisce nell'allarme di chi era nell'esca SSH;
 *   <li><b>stessa sessione</b>: un evento di una sessione (SSH, database) che ha già un allarme
 *       entra in quell'allarme;
 *   <li><b>stessa origine, senza pause</b>: un evento dallo stesso IP di un allarme, con meno di
 *       {@code idle} dall'ultimo evento, ne fa parte;
 *   <li><b>apertura</b>: un allarme nuovo lo apre solo un evento d'attacco (SQL injection, path
 *       traversal, lettura o uso di un honeytoken) o una raffica (almeno {@code burstCount} login falliti, o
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
        List<Ev> todo = db.sql("SELECT " + Ev.COLUMNS + """
                 FROM events WHERE NOT correlated AND timestamp_ <= ? ORDER BY timestamp_, seq""")
                .param(Timestamp.from(now.minus(props.settle())))
                .query(Ev::of).list();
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
        if (e.honeytoken() != null) {
            return honeytokenBridge(e);
        }
        Optional<UUID> open = alarmOfSession(e.session()).or(() -> openAlarmFor(e.ip(), e.ts()));
        if (open.isPresent()) {
            return open.get();
        }
        if (HoneytokenReads.TECHNIQUE.equals(e.technique())) {
            return openAlarm(e.ip(), e.ts(), "honeytoken_read");
        }
        if (ATTACK_TYPES.contains(e.type()) || isBurst(e)) {
            return openAlarm(e.ip(), e.ts(), e.type());
        }
        return null;
    }

    /**
     * Uso di un honeytoken: a chi si attribuisce? A chi l'ha LETTO ({@code honeytoken_read}):
     * prima lo stesso IP (uso diretto), poi la lettura più recente. Se nessuna lettura è nota (per
     * esempio dentro una shell interattiva) valgono la sua sessione e poi i passaggi dall'esca
     * dove era nascosto, ma solo senza ambiguità: lo stesso IP, oppure l'unico IP passato di lì.
     * Con più visitatori non si incolpa nessuno: l'allarme resta sull'indirizzo che ha usato il
     * token. Gli altri eventi della sessione che ha usato il token seguono l'uso.
     */
    private UUID honeytokenBridge(Ev e) {
        Optional<Ev> reader = lastReader(e);
        Optional<UUID> ofSession = reader.isPresent() ? Optional.empty() : alarmOfSession(e.session());
        UUID alarm = ofSession.orElseGet(() -> reader.or(() -> onlyVisitor(e))
                .map(v -> alarmOfVisit(v, e))
                .or(() -> openAlarmFor(e.ip(), e.ts()))
                .orElseGet(() -> openAlarm(e.ip(), e.ts(), e.type())));
        attachSession(e.session(), e.ts(), alarm);
        return alarm;
    }

    /** Allarme di chi è passato dall'esca del token; se non ne aveva, lo apre l'uso del token. */
    private UUID alarmOfVisit(Ev v, Ev use) {
        return alarmOf(v.id()).or(() -> openAlarmFor(v.ip(), v.ts())).orElseGet(() -> {
            // origine nell'indirizzo di chi è passato dall'esca, con il suo percorso fin lì
            UUID alarm = openAlarm(v.ip(), use.ts(), use.type());
            attachSession(v.session(), use.ts(), alarm);
            return alarm;
        });
    }

    /** Allarme più recente della sessione, se ne ha uno. */
    private Optional<UUID> alarmOfSession(String session) {
        return session == null ? Optional.empty() : db.sql("""
                SELECT alarm_id FROM events WHERE session_id = ? AND alarm_id IS NOT NULL
                ORDER BY timestamp_ DESC, seq DESC LIMIT 1""")
                .param(session).query(UUID.class).optional();
    }

    private void attachSession(String session, Instant until, UUID alarm) {
        if (session != null) {
            db.sql("UPDATE events SET alarm_id = ? WHERE session_id = ? AND timestamp_ <= ? AND alarm_id IS NULL")
                    .params(alarm, session, Timestamp.from(until)).update();
        }
    }

    /**
     * Ultima lettura del posto dove è nascosto il token. Si confronta il posto e non solo il
     * token: chi legge un documento con due honeytoken li ha presi entrambi.
     */
    private Optional<Ev> lastReader(Ev e) {
        return db.sql("SELECT " + Ev.COLUMNS + """
                 FROM events WHERE timestamp_ BETWEEN ? AND ? AND details->>'honeytoken_read' IN (
                    SELECT b.honeytoken_id FROM honeytokens a JOIN honeytokens b ON b.placed_in = a.placed_in
                    WHERE a.honeytoken_id = ?)
                ORDER BY (source_ip = ?) DESC, timestamp_ DESC, seq DESC LIMIT 1""")
                .params(Timestamp.from(e.ts().minus(props.idle())), Timestamp.from(e.ts()), e.honeytoken(), e.ip())
                .query(Ev::of).optional();
    }

    /** Ultimo passaggio, dall'esca dove è nascosto il token, dello stesso IP o dell'unico IP visto. */
    private Optional<Ev> onlyVisitor(Ev e) {
        List<Ev> lastOfEachIp = db.sql("SELECT DISTINCT ON (source_ip) " + Ev.COLUMNS + """
                 FROM events WHERE timestamp_ BETWEEN ? AND ? AND trap_id = (
                    SELECT split_part(placed_in, ':', 1) FROM honeytokens WHERE honeytoken_id = ?)
                ORDER BY source_ip, timestamp_ DESC, seq DESC""")
                .params(Timestamp.from(e.ts().minus(props.idle())), Timestamp.from(e.ts()), e.honeytoken())
                .query(Ev::of).list();
        return lastOfEachIp.stream().filter(v -> v.ip().equals(e.ip())).findFirst()
                .or(() -> lastOfEachIp.size() == 1 ? Optional.of(lastOfEachIp.get(0)) : Optional.empty());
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

    private record Ev(UUID id, Instant ts, String type, String ip, String session, String honeytoken,
            String technique) {

        static final String COLUMNS =
                "event_id, timestamp_, event_type, source_ip, session_id, honeytoken_id, mitre_technique ";

        static Ev of(ResultSet rs, int row) throws SQLException {
            return new Ev(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(), rs.getString(3),
                    rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7));
        }
    }
}
