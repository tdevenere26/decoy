package it.poliba.decoy.collector;

import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Stato delle trappole (RF12). Ogni esca lascia nel proprio log un segno di vita almeno ogni 30
 * secondi: se dopo {@code decoy.trap-silence} non è arrivata nessuna riga, la trappola risulta ferma.
 * Vale anche se a fermarsi è la raccolta: in entrambi i casi un attacco non verrebbe visto.
 */
@Component
public class TrapWatch {

    private static final Logger LOG = LoggerFactory.getLogger(TrapWatch.class);

    private final JdbcClient db;
    private final Duration silence;

    public TrapWatch(JdbcClient db, @Value("${decoy.trap-silence}") Duration silence) {
        this.db = db;
        this.silence = silence;
    }

    /** Restituisce le trappole che ha appena segnato come ferme. */
    @Scheduled(fixedDelayString = "${decoy.trap-watch-every}")
    public List<String> check() {
        List<String> stopped = db.sql("""
                UPDATE traps SET status = 'stopped' WHERE status = 'running'
                   AND (last_signal IS NULL OR last_signal < now() - make_interval(secs => ?)) RETURNING trap_id""")
                .param((double) silence.toSeconds()).query(String.class).list();
        if (!stopped.isEmpty()) {
            LOG.warn("nessun segnale da più di {} secondi: {}", silence.toSeconds(), stopped);
        }
        return stopped;
    }
}
