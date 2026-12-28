package it.poliba.decoy.collector.correlation;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Tutti gli eventi che un evento arrivato in ritardo può influenzare, anche indirettamente.
 *
 * <p>Due eventi sono legati se una regola di {@link CorrelationService} può guardarli insieme:
 * stessa sessione, stesso allarme, stesso indirizzo (o l'indirizzo di un altro evento del gruppo)
 * entro la finestra, uso di un honeytoken e passaggio dall'esca dove era nascosto entro la
 * finestra. Il gruppo si allarga finché non cambia più: fuori restano solo eventi, e quindi
 * allarmi, su cui il ritardo non può avere effetto. Rifare la correlazione del gruppo in ordine di
 * tempo dà perciò lo stesso risultato che si avrebbe se tutto fosse arrivato in ordine.
 */
final class RelatedEvents {

    record Row(UUID id, Instant ts, String trap, String ip, String session, String honeytoken, UUID alarm,
            boolean correlated) {
    }

    private final JdbcClient db;
    private final Duration window;

    private final Set<String> ips = new HashSet<>();
    private final Set<String> sessions = new HashSet<>();
    private final Set<UUID> alarms = new HashSet<>();
    private final TreeSet<Instant> times = new TreeSet<>();
    /** Per trappola: quando ci è passato qualcuno del gruppo; quando si è usato un token nascosto lì. */
    private final Map<String, TreeSet<Instant>> visits = new HashMap<>();
    private final Map<String, TreeSet<Instant>> uses = new HashMap<>();
    private final Map<UUID, Row> group = new HashMap<>();
    private Map<String, String> trapOfToken;

    RelatedEvents(JdbcClient db, Duration window) {
        this.db = db;
        this.window = window;
    }

    /** Il gruppo degli eventi indicati, tra quelli fino a {@code limit}. */
    Collection<Row> of(Set<UUID> seeds, Instant from, Instant to, Instant limit) {
        trapOfToken = new HashMap<>();
        db.sql("SELECT honeytoken_id, split_part(placed_in, ':', 1) FROM honeytokens")
                .query((rs, i) -> trapOfToken.put(rs.getString(1), rs.getString(2))).list();
        Instant lo = from.minus(window);
        Instant hi = to.plus(window);
        while (true) {
            List<Row> rows = load(lo, hi, limit);
            grow(rows, seeds);
            // il gruppo può toccare i bordi dell'intervallo letto: si allarga e si rilegge
            Instant needLo = min(times.first().minus(window), extent("min"));
            Instant needHi = max(times.last().plus(window), extent("max"));
            if (!needLo.isBefore(lo) && !needHi.isAfter(hi)) {
                return new LinkedHashSet<>(group.values());
            }
            lo = min(lo, needLo.minus(window));
            hi = max(hi, needHi.plus(window));
        }
    }

    private List<Row> load(Instant lo, Instant hi, Instant limit) {
        return db.sql("""
                SELECT event_id, timestamp_, trap_id, source_ip, session_id, honeytoken_id, alarm_id, correlated
                FROM events WHERE timestamp_ BETWEEN ? AND ? AND timestamp_ <= ? ORDER BY timestamp_, seq""")
                .params(Timestamp.from(lo), Timestamp.from(hi), Timestamp.from(limit))
                .query((rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getObject(7, UUID.class), rs.getBoolean(8)))
                .list();
    }

    /** Primo o ultimo evento delle sessioni e degli allarmi del gruppo, ovunque siano. */
    private Instant extent(String minOrMax) {
        Timestamp t = db.sql("SELECT " + minOrMax + "(timestamp_) FROM events WHERE session_id IN (SELECT unnest(?::text[])) OR alarm_id IN (SELECT unnest(?::uuid[]))")
                .params(sessions.toArray(String[]::new), CorrelationService.uuids(alarms))
                .query((rs, i) -> rs.getTimestamp(1)).list().get(0);
        return t == null ? times.first() : t.toInstant();
    }

    private void grow(List<Row> rows, Set<UUID> seeds) {
        for (Row r : rows) {
            if (seeds.contains(r.id())) {
                add(r);
            }
        }
        // avanti e indietro: una catena di eventi legati uno all'altro entra in un solo passaggio
        int before;
        do {
            before = group.size();
            for (Row r : rows) {
                addIfRelated(r);
            }
            for (int i = rows.size() - 1; i >= 0; i--) {
                addIfRelated(rows.get(i));
            }
        } while (group.size() > before);
    }

    private void addIfRelated(Row r) {
        if (group.containsKey(r.id())) {
            return;
        }
        String hiddenIn = r.honeytoken() == null ? null : trapOfToken.get(r.honeytoken());
        if ((r.session() != null && sessions.contains(r.session()))
                || (r.alarm() != null && alarms.contains(r.alarm()))
                || (ips.contains(r.ip()) && any(times, r.ts().minus(window), r.ts().plus(window)))
                || (hiddenIn != null && any(visits.get(hiddenIn), r.ts().minus(window), r.ts()))
                || any(uses.get(r.trap()), r.ts(), r.ts().plus(window))) {
            add(r);
        }
    }

    private void add(Row r) {
        group.put(r.id(), r);
        ips.add(r.ip());
        times.add(r.ts());
        visits.computeIfAbsent(r.trap(), k -> new TreeSet<>()).add(r.ts());
        if (r.session() != null) {
            sessions.add(r.session());
        }
        if (r.alarm() != null) {
            alarms.add(r.alarm());
        }
        if (r.honeytoken() != null && trapOfToken.get(r.honeytoken()) != null) {
            uses.computeIfAbsent(trapOfToken.get(r.honeytoken()), k -> new TreeSet<>()).add(r.ts());
        }
    }

    private static boolean any(TreeSet<Instant> set, Instant from, Instant to) {
        Instant first = set == null ? null : set.ceiling(from);
        return first != null && !first.isAfter(to);
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    private static Instant max(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }
}
