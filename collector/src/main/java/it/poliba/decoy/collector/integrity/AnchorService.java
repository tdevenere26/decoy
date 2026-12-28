package it.poliba.decoy.collector.integrity;

import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Scrive periodicamente l'ultima impronta della catena nel file delle ancore (RS6).
 *
 * <p>La catena da sola non si accorge se le tolgono la coda. Con l'ancora sì; restano scoperti
 * solo gli eventi arrivati dopo l'ultima, cioè al massimo quelli di {@code anchor-every}.
 */
@Component
public class AnchorService {

    private static final Logger LOG = LoggerFactory.getLogger(AnchorService.class);

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final AnchorFile file;
    private final Clock clock;
    private boolean warned;

    public AnchorService(JdbcClient db, PlatformTransactionManager transactions, AnchorFile file, Clock clock) {
        this.db = db;
        this.tx = new TransactionTemplate(transactions);
        this.file = file;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${decoy.integrity.anchor-every:PT30S}", initialDelayString = "PT5S")
    public void anchor() {
        if (!file.available()) {
            if (!warned) {
                LOG.warn("cartella delle ancore assente o non scrivibile: la catena degli eventi non viene ancorata");
                warned = true;
            }
            return;
        }
        tx.executeWithoutResult(status -> {
            EventChain.lock(db, EventChain.LOCK); // nessun inserimento a metà mentre si scrive l'ancora
            record Head(long seq, String hash) {
            }
            Head head = db.sql("SELECT seq, hash FROM events WHERE hash IS NOT NULL ORDER BY seq DESC LIMIT 1")
                    .query((rs, i) -> new Head(rs.getLong(1), rs.getString(2))).optional().orElse(null);
            List<AnchorFile.Line> lines = file.read();
            AnchorFile.Line last = lines.stream().filter(l -> l.type().equals(AnchorFile.ANCHOR))
                    .reduce((a, b) -> b).orElse(null);
            if (last != null && last.seq() > AnchorFile.base(lines)) {
                String now = db.sql("SELECT coalesce(hash, '') FROM events WHERE seq = ?").param(last.seq()).query(String.class).optional().orElse(null);
                if (!last.hash().equals(now)) {
                    LOG.error("l'evento {} ancorato il {} manca o è cambiato: possibile manomissione, lanciare la verifica",
                            last.seq(), last.at());
                }
            }
            if (head != null && (last == null || head.seq() != last.seq())) {
                file.append(new AnchorFile.Line(AnchorFile.ANCHOR, clock.instant(), head.seq(), head.hash()));
            }
        });
    }
}
