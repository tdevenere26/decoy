package it.poliba.decoy.collector.integrity;

import it.poliba.decoy.collector.correlation.CorrelationService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Conservazione limitata degli eventi (RS15). SPENTA se {@code decoy.retention.keep} è zero.
 *
 * <p>Cancella solo dall'inizio della catena e solo fino a un'ancora più vecchia del limite: il
 * segmento tolto era intero, e quello che resta comincia da un'impronta scritta nel file delle
 * ancore, quindi si verifica ancora. L'età è quella dell'ancora (quando gli eventi erano già
 * arrivati), non l'orario scritto dalla trappola, che un'esca compromessa potrebbe falsare. L'ultimo
 * evento resta sempre: serve a continuare la catena. Se la catena non è integra non si cancella
 * niente: sarebbe far sparire la prova.
 */
@Component
public class RetentionService {

    private static final Logger LOG = LoggerFactory.getLogger(RetentionService.class);

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final AnchorFile file;
    private final Clock clock;
    private final Duration keep;

    public RetentionService(JdbcClient db, PlatformTransactionManager transactions, AnchorFile file, Clock clock,
            @Value("${decoy.retention.keep:PT0S}") Duration keep) {
        this.db = db;
        this.tx = new TransactionTemplate(transactions);
        this.file = file;
        this.clock = clock;
        this.keep = keep;
    }

    @Scheduled(fixedDelayString = "${decoy.retention.every:PT1H}", initialDelayString = "PT1M")
    public void clean() {
        if (keep.isPositive() && file.available()) {
            tx.executeWithoutResult(status -> clean(clock.instant().minus(keep)));
        }
    }

    private void clean(Instant limit) {
        EventChain.lock(db, CorrelationService.LOCK); // la correlazione non deve trovarsi eventi spariti a metà giro
        EventChain.lock(db, EventChain.LOCK);
        List<AnchorFile.Line> lines = file.read();
        long base = AnchorFile.base(lines);
        long newest = db.sql("SELECT coalesce(max(seq), 0) FROM events").query(Long.class).single();
        AnchorFile.Line upTo = lines.stream()
                .filter(l -> l.type().equals(AnchorFile.ANCHOR) && l.seq() > base && l.seq() < newest && l.at().isBefore(limit))
                .reduce((a, b) -> b).orElse(null);
        if (upTo == null) {
            return;
        }
        List<String> problems = ChainVerifier.problems(db, lines);
        if (!problems.isEmpty()) {
            LOG.error("conservazione sospesa, la catena degli eventi non è integra: {}", problems.get(0));
            return;
        }
        // prima la riga nel file: se la transazione poi fallisce gli eventi ci sono ancora, e la
        // verifica accetta comunque una catena più lunga del previsto
        file.append(new AnchorFile.Line(AnchorFile.RETENTION, clock.instant(), upTo.seq(), upTo.hash()));
        int events = db.sql("DELETE FROM events WHERE seq <= ?").param(upTo.seq()).update();
        int alarms = db.sql("DELETE FROM alarms a WHERE NOT EXISTS (SELECT 1 FROM events e WHERE e.alarm_id = a.alarm_id)").update();
        int sessions = db.sql("DELETE FROM sessions s WHERE NOT EXISTS (SELECT 1 FROM events e WHERE e.session_id = s.session_id)").update();
        LOG.info("conservazione: cancellati {} eventi fino al numero {}, {} allarmi e {} sessioni rimasti vuoti",
                events, upTo.seq(), alarms, sessions);
    }
}
