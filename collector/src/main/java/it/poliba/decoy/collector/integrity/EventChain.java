package it.poliba.decoy.collector.integrity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Catena d'integrità degli eventi (RS6): {@code hash = SHA-256(hash precedente + evento canonico)}.
 *
 * <p>L'evento canonico si calcola dai valori SALVATI, non da quelli ricevuti: PostgreSQL riordina
 * i campi di un jsonb e arrotonda gli orari al microsecondo, e chi verifica ha solo quelli. Non ne
 * fanno parte alarm_id e correlated, che la correlazione cambia dopo.
 * L'ordine è quello di arrivo (seq). Chi inserisce tiene {@link #LOCK} fino alla fine della
 * transazione: due inserimenti insieme si aggancerebbero allo stesso precedente.
 */
@Component
@Order(-5)
public class EventChain implements ApplicationRunner {

    /** Un inserimento alla volta; anche ancore e conservazione lo prendono. */
    static final long LOCK = 0x4445434f59_02L;
    /** "Precedente" del primo evento in assoluto. */
    static final String GENESIS = "0".repeat(64);
    /** Evento canonico: un array JSON con i campi in ordine fisso e l'orario in UTC. */
    public static final String CANONICAL = """
            jsonb_build_array(seq, event_id, to_char(timestamp_ AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
              trap_id, trap_type, event_type, source_ip, session_id, honeytoken_id, chain_run_id, mitre_technique,
              fingerprint, details)::text""";
    private static final Logger LOG = LoggerFactory.getLogger(EventChain.class);
    private static final int CHUNK = 2000;

    record Row(long seq, String canonical, String prev, String hash) {
    }

    private final JdbcClient db;
    private final AnchorFile anchors;

    public EventChain(JdbcClient db, AnchorFile anchors) {
        this.db = db;
        this.anchors = anchors;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        sealIfNew(anchors);
    }

    /** Da chiamare PRIMA dell'inserimento, nella stessa transazione. */
    public void lock() {
        lock(db, LOCK);
    }

    static void lock(JdbcClient db, long key) {
        db.sql("SELECT pg_advisory_xact_lock(?)").param(key).query((rs, i) -> 0).list();
    }

    /** Aggancia alla catena l'evento appena inserito. */
    public void append(long seq, String canonical) {
        String prev = db.sql("SELECT hash FROM events WHERE seq < ? AND hash IS NOT NULL ORDER BY seq DESC LIMIT 1")
                .param(seq).query(String.class).optional().orElse(GENESIS);
        seal(seq, prev, hash(prev, canonical));
    }

    private void seal(long seq, String prev, String hash) {
        db.sql("UPDATE events SET prev_hash = ?, hash = ? WHERE seq = ?").params(prev, hash, seq).update();
    }

    /**
     * Un database creato prima della catena ha eventi senza impronta: si sigillano com'erano, una
     * volta sola. Se però c'è già un'ancora o qualche impronta, eventi senza impronta non sono
     * "vecchi" ma manomessi: non si toccano, e la verifica li segnala.
     */
    @Transactional
    public void sealIfNew(AnchorFile file) {
        lock();
        if (db.sql("SELECT count(*) FROM events WHERE hash IS NULL").query(Long.class).single() == 0) {
            return;
        }
        if (db.sql("SELECT count(*) FROM events WHERE hash IS NOT NULL").query(Long.class).single() > 0 || !file.read().isEmpty()) {
            LOG.error("eventi senza impronta in una catena già iniziata: possibile manomissione, lanciare la verifica");
            return;
        }
        LOG.info("catena d'integrità iniziata su {} eventi già presenti", sealAll());
    }

    /** Calcola da capo tutte le impronte. */
    @Transactional
    public long sealAll() {
        lock();
        String prev = GENESIS;
        long n = 0;
        long last = Long.MIN_VALUE;
        for (List<Row> rows = after(db, last); !rows.isEmpty(); rows = after(db, last)) {
            for (Row r : rows) {
                String h = hash(prev, r.canonical());
                seal(r.seq(), prev, h);
                prev = h;
                last = r.seq();
                n++;
            }
        }
        return n;
    }

    /** Eventi dopo {@code seq}, nell'ordine della catena, un blocco alla volta. */
    static List<Row> after(JdbcClient db, long seq) {
        return db.sql("SELECT seq, " + CANONICAL + " AS canonical, prev_hash, hash FROM events WHERE seq > ? ORDER BY seq LIMIT ?")
                .params(seq, CHUNK)
                .query((rs, i) -> new Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4))).list();
    }

    static String hash(String prev, String canonical) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((prev + canonical).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
