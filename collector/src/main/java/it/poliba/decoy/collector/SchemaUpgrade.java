package it.poliba.decoy.collector;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Porta allo schema attuale un database eventi creato da una versione precedente.
 *
 * <p>collector/db/01_schema.sql si esegue solo su un volume vuoto: chi ha già il laboratorio
 * avrebbe ancora i vincoli vecchi. Ogni passo controlla prima se serve, quindi su un database
 * già aggiornato non fa nulla. Gira prima di TrapCatalog, che può registrare tipi nuovi.
 */
@Component
@Order(-10)
public class SchemaUpgrade implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(SchemaUpgrade.class);

    private final JdbcClient db;

    public SchemaUpgrade(JdbcClient db) {
        this.db = db;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // il tipo di trappola: da un elenco fisso al solo formato (RF2)
        if (db.sql("SELECT count(*) FROM pg_constraint WHERE conrelid = 'traps'::regclass AND conname = 'traps_trap_type_check'")
                .query(Long.class).single() > 0) {
            db.sql("ALTER TABLE traps DROP CONSTRAINT traps_trap_type_check, "
                    + "ADD CONSTRAINT traps_trap_type_formato CHECK (trap_type ~ '^[a-z][a-z0-9]{1,9}$')").update();
            LOG.info("database eventi aggiornato: ammessi tipi di trappola nuovi");
        }
        // il segnale di vita delle trappole (RF12)
        db.sql("ALTER TABLE traps ADD COLUMN IF NOT EXISTS last_signal timestamptz").update();
        // HT-04 (RF4) è arrivato dopo: senza la riga nel catalogo il suo uso verrebbe respinto
        if (db.sql("INSERT INTO honeytokens(honeytoken_id, type, placed_in) VALUES "
                + "('HT-04', 'credenziale', 'web-01:/documenti/accesso-server-backup.txt') ON CONFLICT DO NOTHING")
                .update() > 0) {
            LOG.info("database eventi aggiornato: aggiunto HT-04 al catalogo degli honeytoken");
        }
    }
}
