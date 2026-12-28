package it.poliba.decoy.collector.correlation;

import it.poliba.decoy.collector.HoneytokenReads;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
 * serve solo per confrontare atteso e rilevato. Stessi eventi, stesso risultato, anche se
 * arrivano in un altro ordine ({@link #reopenIfLate}).
 */
@Service
public class CorrelationService {

    private static final Logger LOG = LoggerFactory.getLogger(CorrelationService.class);
    private static final Set<String> ATTACK_TYPES = Set.of("sql_injection", "path_traversal", "honeytoken_used");

    /** Eventi esaminati in una transazione: con molti arretrati si procede a lotti. */
    private static final int BATCH = 1000;
    /** Un solo giro di correlazione alla volta, anche tra processi diversi (e mai durante la conservazione). */
    public static final long LOCK = 0x4445434f59_01L;

    private final JdbcClient db;
    private final CorrelationProperties props;
    private final Clock clock;
    private final TransactionTemplate tx;

    public CorrelationService(JdbcClient db, CorrelationProperties props, Clock clock,
            PlatformTransactionManager transactions) {
        this.db = db;
        this.props = props;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    @Scheduled(fixedDelayString = "${decoy.correlation.every:PT2S}")
    public void scheduled() {
        if (props.enabled()) {
            correlate(clock.instant());
        }
    }

    /**
     * Esamina gli eventi arrivati fino a {@code now - settle}; restituisce quanti ne ha esaminati.
     * Ogni lotto è una transazione: chi legge vede gli allarmi prima o dopo il lotto, mai a metà.
     */
    public int correlate(Instant now) {
        Instant limit = now.minus(props.settle());
        int total = 0;
        int n;
        do {
            n = tx.execute(status -> correlateBatch(limit));
            total += n;
        } while (n >= BATCH);
        return total;
    }

    private int correlateBatch(Instant limit) {
        db.sql("SELECT pg_advisory_xact_lock(?)").param(LOCK).query((rs, i) -> 0).list();
        List<Ev> todo = db.sql("SELECT " + Ev.COLUMNS + """
                 FROM events WHERE NOT correlated AND timestamp_ <= ? ORDER BY timestamp_, seq LIMIT ?""")
                .params(Timestamp.from(limit), BATCH).query(Ev::of).list();
        if (todo.isEmpty()) {
            return 0;
        }
        Reopened reopened = reopenIfLate(todo, limit);
        if (!reopened.events().isEmpty()) {
            Set<UUID> ids = new LinkedHashSet<>(reopened.events());
            todo.forEach(e -> ids.add(e.id()));
            todo = db.sql("SELECT " + Ev.COLUMNS + " FROM events WHERE event_id IN (SELECT unnest(?::uuid[])) ORDER BY timestamp_, seq")
                    .param(uuids(ids)).query(Ev::of).list();
        }
        OpenAlarms open = loadOpenAlarms(todo.get(0).ts(), todo.get(todo.size() - 1).ts());
        Set<UUID> touched = new LinkedHashSet<>();
        for (Ev e : todo) {
            UUID alarm = alarmOf(e.id()).orElseGet(() -> decide(e, open));
            if (alarm != null) {
                db.sql("UPDATE events SET alarm_id = ? WHERE event_id = ? AND alarm_id IS NULL")
                        .params(alarm, e.id()).update();
                open.extend(alarm, e.ts());
                touched.add(alarm);
            }
        }
        db.sql("UPDATE events SET correlated = true WHERE event_id IN (SELECT unnest(?::uuid[]))")
                .param(uuids(todo.stream().map(Ev::id).toList())).update();
        touched = keepOldIds(reopened, touched);
        touched.forEach(this::refresh);
        if (!touched.isEmpty()) {
            LOG.info("correlazione: {} eventi esaminati, allarmi aggiornati {}", todo.size(), touched);
        }
        return todo.size();
    }

    /** Eventi rimessi in esame per un ritardo, con l'allarme che avevano (id e data di creazione). */
    private record Reopened(Set<UUID> events, Map<UUID, UUID> oldAlarmOf, Map<UUID, Timestamp> createdAt,
            List<UUID> byFirstEvent) {
        static final Reopened NONE = new Reopened(Set.of(), Map.of(), Map.of(), List.of());
    }

    /**
     * Eventi più vecchi di altri già esaminati (una sorgente è rimasta indietro): il gruppo di
     * eventi che possono influenzare torna da esaminare, così le regole lo rivedono in ordine di
     * tempo. Gli allarmi fuori dal gruppo non si toccano.
     */
    private Reopened reopenIfLate(List<Ev> todo, Instant limit) {
        Timestamp last = db.sql("SELECT timestamp_ FROM events WHERE correlated ORDER BY timestamp_ DESC LIMIT 1")
                .query((rs, i) -> rs.getTimestamp(1)).optional().orElse(null);
        if (last == null || !todo.get(0).ts().isBefore(last.toInstant())) {
            return Reopened.NONE;
        }
        List<Ev> late = todo.stream().filter(e -> e.ts().isBefore(last.toInstant())).toList();
        Collection<RelatedEvents.Row> group = new RelatedEvents(db,
                props.idle().compareTo(props.burstWindow()) > 0 ? props.idle() : props.burstWindow())
                .of(new HashSet<>(late.stream().map(Ev::id).toList()), late.get(0).ts(), late.get(late.size() - 1).ts(), limit);
        if (group.stream().noneMatch(r -> r.correlated() && r.ts().isAfter(late.get(0).ts()))) {
            return Reopened.NONE; // i già esaminati del gruppo sono tutti precedenti: l'ordine è giusto
        }
        Set<UUID> events = new LinkedHashSet<>();
        Map<UUID, UUID> oldAlarmOf = new HashMap<>();
        for (RelatedEvents.Row r : group) {
            events.add(r.id());
            if (r.alarm() != null) {
                oldAlarmOf.put(r.id(), r.alarm());
            }
        }
        String alarms = uuids(new HashSet<>(oldAlarmOf.values()));
        Map<UUID, Timestamp> createdAt = new HashMap<>();
        db.sql("SELECT alarm_id, created_at FROM alarms WHERE alarm_id IN (SELECT unnest(?::uuid[]))").param(alarms)
                .query((rs, i) -> createdAt.put(rs.getObject(1, UUID.class), rs.getTimestamp(2))).list();
        db.sql("UPDATE events SET alarm_id = NULL, correlated = false WHERE event_id IN (SELECT unnest(?::uuid[]))")
                .param(uuids(events)).update();
        db.sql("DELETE FROM alarms WHERE alarm_id IN (SELECT unnest(?::uuid[]))").param(alarms).update();
        LOG.info("correlazione: {} eventi arrivati in ritardo, rivisti {} eventi e {} allarmi",
                late.size(), events.size(), createdAt.size());
        return new Reopened(events, oldAlarmOf, createdAt,
                group.stream().filter(r -> r.alarm() != null)
                        .sorted(Comparator.comparing(RelatedEvents.Row::ts)).map(RelatedEvents.Row::alarm).distinct().toList());
    }

    /**
     * Gli allarmi rifatti riprendono identificativo e data di creazione di quello vecchio con cui
     * hanno più eventi in comune (a parità, quello iniziato prima): chi stava guardando un allarme lo ritrova, corretto. Un vecchio
     * allarme sparisce solo se i suoi eventi sono confluiti in un altro.
     */
    private Set<UUID> keepOldIds(Reopened reopened, Set<UUID> touched) {
        if (reopened.oldAlarmOf().isEmpty()) {
            return touched;
        }
        record Pair(UUID fresh, UUID old) {
        }
        Map<Pair, Integer> common = new HashMap<>();
        db.sql("SELECT event_id, alarm_id FROM events WHERE alarm_id IS NOT NULL AND event_id IN (SELECT unnest(?::uuid[]))")
                .param(uuids(reopened.oldAlarmOf().keySet()))
                .query((rs, i) -> common.merge(new Pair(rs.getObject(2, UUID.class),
                        reopened.oldAlarmOf().get(rs.getObject(1, UUID.class))), 1, Integer::sum)).list();
        Map<UUID, UUID> oldOf = new HashMap<>();
        common.entrySet().stream()
                .sorted(Map.Entry.<Pair, Integer>comparingByValue().reversed()
                        .thenComparing(c -> reopened.byFirstEvent().indexOf(c.getKey().old())))
                .forEach(c -> {
                    if (!oldOf.containsKey(c.getKey().fresh()) && !oldOf.containsValue(c.getKey().old())) {
                        oldOf.put(c.getKey().fresh(), c.getKey().old());
                    }
                });
        oldOf.forEach((fresh, old) -> {
            db.sql("""
                    INSERT INTO alarms(alarm_id, created_at, attacker_ip, opened_by, first_event_at, last_event_at)
                    SELECT ?, ?, attacker_ip, opened_by, first_event_at, last_event_at FROM alarms WHERE alarm_id = ?""")
                    .params(old, reopened.createdAt().get(old), fresh).update();
            db.sql("UPDATE events SET alarm_id = ? WHERE alarm_id = ?").params(old, fresh).update();
            db.sql("DELETE FROM alarms WHERE alarm_id = ?").param(fresh).update();
        });
        Set<UUID> ids = new LinkedHashSet<>();
        touched.forEach(t -> ids.add(oldOf.getOrDefault(t, t)));
        return ids;
    }

    /**
     * Elenco di UUID nel formato di un array di PostgreSQL. Si usa con "IN (SELECT unnest(...))":
     * con "= ANY(...)" PostgreSQL scorre l'elenco per ogni riga della tabella.
     */
    static String uuids(Collection<UUID> ids) {
        return ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
    }

    private UUID decide(Ev e, OpenAlarms alarms) {
        if (e.honeytoken() != null) {
            return honeytokenBridge(e, alarms);
        }
        Optional<UUID> open = alarmOfSession(e.session()).or(() -> alarms.find(e.ip(), e.ts()));
        if (open.isPresent()) {
            return open.get();
        }
        if (HoneytokenReads.TECHNIQUE.equals(e.technique())) {
            return openAlarm(alarms, e.ip(), e.ts(), "honeytoken_read");
        }
        if (ATTACK_TYPES.contains(e.type()) || isBurst(e)) {
            return openAlarm(alarms, e.ip(), e.ts(), e.type());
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
    private UUID honeytokenBridge(Ev e, OpenAlarms alarms) {
        Optional<Ev> reader = lastReader(e);
        Optional<UUID> ofSession = reader.isPresent() ? Optional.empty() : alarmOfSession(e.session());
        UUID alarm = ofSession.orElseGet(() -> reader.or(() -> onlyVisitor(e))
                .map(v -> alarmOfVisit(v, e, alarms))
                .or(() -> alarms.find(e.ip(), e.ts()))
                .orElseGet(() -> openAlarm(alarms, e.ip(), e.ts(), e.type())));
        attachSession(e.session(), e.ts(), alarm);
        return alarm;
    }

    /** Allarme di chi è passato dall'esca del token; se non ne aveva, lo apre l'uso del token. */
    private UUID alarmOfVisit(Ev v, Ev use, OpenAlarms alarms) {
        return alarmOf(v.id()).or(() -> alarms.find(v.ip(), v.ts())).orElseGet(() -> {
            // origine nell'indirizzo di chi è passato dall'esca, con il suo percorso fin lì
            UUID alarm = openAlarm(alarms, v.ip(), use.ts(), use.type());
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

    /**
     * Allarmi a cui gli eventi del lotto possono ancora aggiungersi, con l'ora dell'ultimo evento.
     * Si tengono in memoria: aggiornare la stessa riga di alarms a ogni evento rallenta sempre di
     * più. Nel database i valori si scrivono a fine lotto ({@link #refresh}).
     */
    private static final class OpenAlarms {
        private record Alarm(String ip, Instant last) {
        }

        private final Map<UUID, Alarm> alarms = new HashMap<>();
        private final Map<String, Set<UUID>> byIp = new HashMap<>();
        private final Duration idle;

        OpenAlarms(Duration idle) {
            this.idle = idle;
        }

        void put(UUID id, String ip, Instant last) {
            alarms.put(id, new Alarm(ip, last));
            byIp.computeIfAbsent(ip, k -> new LinkedHashSet<>()).add(id);
        }

        void extend(UUID id, Instant ts) {
            alarms.computeIfPresent(id, (k, a) -> ts.isAfter(a.last()) ? new Alarm(a.ip(), ts) : a);
        }

        /** Allarme dello stesso IP con l'ultimo evento a meno di {@code idle}; tra più d'uno, il più recente. */
        Optional<UUID> find(String ip, Instant ts) {
            return byIp.getOrDefault(ip, Set.of()).stream()
                    .filter(id -> Duration.between(alarms.get(id).last(), ts).abs().compareTo(idle) <= 0)
                    .max(Comparator.comparing(id -> alarms.get(id).last()));
        }
    }

    private OpenAlarms loadOpenAlarms(Instant first, Instant last) {
        OpenAlarms open = new OpenAlarms(props.idle());
        // il passaggio dall'esca può precedere l'uso del token di "idle": la finestra è doppia
        db.sql("SELECT alarm_id, attacker_ip, last_event_at FROM alarms WHERE last_event_at BETWEEN ? AND ? ORDER BY last_event_at, alarm_id")
                .params(Timestamp.from(first.minus(props.idle()).minus(props.idle())), Timestamp.from(last.plus(props.idle())))
                .query((rs, i) -> {
                    open.put(rs.getObject(1, UUID.class), rs.getString(2), rs.getTimestamp(3).toInstant());
                    return 0;
                }).list();
        return open;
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
    private UUID openAlarm(OpenAlarms alarms, String ip, Instant ts, String openedBy) {
        UUID alarm = UUID.randomUUID();
        db.sql("INSERT INTO alarms(alarm_id, attacker_ip, opened_by, first_event_at, last_event_at, path_, techniques, traps) "
                        + "VALUES (?, ?, ?, ?, ?, '[]', '[]', '[]')")
                .params(alarm, ip, openedBy, Timestamp.from(ts), Timestamp.from(ts)).update();
        db.sql("UPDATE events SET alarm_id = ? WHERE alarm_id IS NULL AND source_ip = ? AND timestamp_ BETWEEN ? AND ?")
                .params(alarm, ip, Timestamp.from(ts.minus(props.idle())), Timestamp.from(ts)).update();
        alarms.put(alarm, ip, ts);
        LOG.info("allarme aperto {} da {} ({})", alarm, ip, openedBy);
        return alarm;
    }

    private Optional<UUID> alarmOf(UUID eventId) {
        return db.sql("SELECT alarm_id FROM events WHERE event_id = ? AND alarm_id IS NOT NULL")
                .param(eventId).query(UUID.class).optional();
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
