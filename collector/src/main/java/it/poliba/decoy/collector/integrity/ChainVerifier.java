package it.poliba.decoy.collector.integrity;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * Verifica della catena d'integrità (RS6): ricalcola ogni impronta e la confronta con le ancore.
 *
 * <p>Comando (non avvia il collettore e non scrive nulla):
 * {@code docker compose run --rm -T collector verifica}. Esce con 0 se la catena è integra, 1 se è
 * stata manomessa, 2 se la verifica non si può fare.
 */
public final class ChainVerifier {

    private static final int MAX_LISTED = 20;

    /** Esito: problemi trovati (vuoto = integra), eventi controllati, ancore, eventi dopo l'ultima ancora. */
    public record Report(List<String> problems, long events, int anchors, long notAnchored) {
    }

    private ChainVerifier() {
    }

    /** Il comando "verifica", con le stesse variabili d'ambiente del collettore. */
    public static int command() {
        try {
            String dir = System.getenv().getOrDefault("DECOY_INTEGRITY_ANCHOR_DIR", "/anchors");
            Report r = verify(System.getenv("EVENTS_DB_URL"), System.getenv("EVENTS_DB_USER"),
                    System.getenv("EVENTS_DB_PASSWORD"), Path.of(dir));
            System.out.println("eventi controllati: " + r.events() + ", ancore: " + r.anchors()
                    + ", eventi dopo l'ultima ancora: " + r.notAnchored());
            if (r.anchors() == 0) {
                System.out.println("ATTENZIONE: nessuna ancora, un taglio della coda non si potrebbe scoprire");
            }
            r.problems().stream().limit(MAX_LISTED).forEach(p -> System.out.println("MANOMISSIONE: " + p));
            if (r.problems().size() > MAX_LISTED) {
                System.out.println("... e altri " + (r.problems().size() - MAX_LISTED) + " problemi");
            }
            System.out.println(r.problems().isEmpty() ? "CATENA INTEGRA" : "CATENA NON INTEGRA");
            return r.problems().isEmpty() ? 0 : 1;
        } catch (SQLException | RuntimeException ex) {
            System.out.println("VERIFICA NON RIUSCITA: " + ex.getMessage());
            return 2;
        }
    }

    public static Report verify(String url, String user, String password, Path anchorDir) throws SQLException {
        try (Connection data = DriverManager.getConnection(url, user, password);
                Connection guard = DriverManager.getConnection(url, user, password)) {
            // database e file si leggono allo stesso istante: con il lock preso nessuno inserisce,
            // àncora o cancella. Poi si lascia subito: la verifica lavora su quella fotografia.
            guard.setAutoCommit(false);
            data.setAutoCommit(false);
            data.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            data.setReadOnly(true);
            List<AnchorFile.Line> lines;
            try (Statement g = guard.createStatement(); Statement d = data.createStatement()) {
                g.execute("SELECT pg_advisory_xact_lock(" + EventChain.LOCK + ")");
                d.execute("SELECT count(*) FROM events");
                lines = new AnchorFile(anchorDir.toString()).read();
                guard.rollback();
            }
            JdbcClient db = JdbcClient.create(new SingleConnectionDataSource(data, true));
            long last = lines.stream().mapToLong(AnchorFile.Line::seq).max().orElse(0);
            return new Report(problems(db, lines),
                    db.sql("SELECT count(*) FROM events").query(Long.class).single(),
                    (int) lines.stream().filter(l -> l.type().equals(AnchorFile.ANCHOR)).count(),
                    db.sql("SELECT count(*) FROM events WHERE seq > ?").param(last).query(Long.class).single());
        }
    }

    static List<String> problems(JdbcClient db, List<AnchorFile.Line> lines) {
        List<String> problems = new ArrayList<>();
        long base = AnchorFile.base(lines);
        // da dove può cominciare la catena: dal primo evento in assoluto o da dopo una cancellazione
        // della conservazione
        Set<String> starts = new HashSet<>(Set.of(EventChain.GENESIS));
        Map<Long, String> anchored = new HashMap<>();
        for (AnchorFile.Line l : lines) {
            if (l.type().equals(AnchorFile.RETENTION)) {
                starts.add(l.hash());
            }
            String other = anchored.put(l.seq(), l.hash());
            if (other != null && !other.equals(l.hash())) {
                problems.add("due ancore diverse per l'evento " + l.seq());
            }
        }
        Map<Long, String> found = new HashMap<>();
        String prev = null;
        long last = Long.MIN_VALUE;
        for (List<EventChain.Row> rows = EventChain.after(db, last); !rows.isEmpty(); rows = EventChain.after(db, last)) {
            for (EventChain.Row r : rows) {
                if (r.hash() == null || r.prev() == null) {
                    problems.add("evento " + r.seq() + ": senza impronta");
                } else if (!EventChain.hash(r.prev(), r.canonical()).equals(r.hash())) {
                    problems.add("evento " + r.seq() + ": il contenuto non corrisponde all'impronta");
                } else if (prev == null ? !starts.contains(r.prev()) : !prev.equals(r.prev())) {
                    problems.add("evento " + r.seq() + ": non segue il precedente, prima di lui mancano eventi");
                }
                prev = r.hash() == null ? "" : r.hash();
                last = r.seq();
                if (anchored.containsKey(r.seq())) {
                    found.put(r.seq(), prev);
                }
            }
        }
        anchored.forEach((seq, hash) -> {
            String now = found.get(seq);
            if (now == null ? seq > base : !now.equals(hash)) {
                problems.add("evento " + seq + (now == null ? ": manca, ma c'è la sua ancora" : ": impronta diversa da quella nell'ancora"));
            }
        });
        return problems;
    }
}
