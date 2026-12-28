package it.poliba.decoy.webpanel;

import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * All'avvio scrive nell'archivio i documenti con gli honeytoken del pannello:
 * <ul>
 *   <li>HT-01, le credenziali del ruolo "backup" del database esca: se qualcuno le usa, il log del
 *       database lo registra;
 *   <li>HT-04 (RF4), le credenziali dell'account SSH di servizio svc-backup dell'esca SSH: se
 *       qualcuno le usa, il proxy SSH registra il login e il collettore lo riconosce.
 * </ul>
 * I valori arrivano dalle variabili d'ambiente, mai dall'immagine.
 */
@Component
class DocumentSeeder implements ApplicationRunner {

    static final String HT01_FILE = "accesso-db-backup.txt";
    /** Il collettore conosce questo percorso come posto di HT-04 (catalogo honeytokens). */
    static final String HT04_FILE = "accesso-server-backup.txt";

    private final Path base;
    private final String ht01Password;
    private final String ht04Password;

    DocumentSeeder(@Value("${decoy.documents-dir}") String base,
            @Value("${decoy.ht01-password:}") String ht01Password,
            @Value("${decoy.ht04-password:}") String ht04Password) {
        this.base = Path.of(base);
        this.ht01Password = ht01Password;
        this.ht04Password = ht04Password;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        if (ht01Password.isBlank()) {
            System.err.println("ATTENZIONE: HT01_DB_PASSWORD vuota, documento HT-01 non creato");
            return;
        }
        Files.createDirectories(base);
        Files.writeString(base.resolve(HT01_FILE), """
                Accesso al database per lo script di backup notturno
                ----------------------------------------------------
                Host:      db-prod.internal
                Porta:     5432
                Database:  gestionale
                Utente:    backup
                Password:  %s

                Da NON condividere. Per modifiche chiedere all'amministratore di sistema.
                """.formatted(ht01Password));
        if (ht04Password.isBlank()) {
            System.err.println("ATTENZIONE: HT04_SSH_PASSWORD vuota, documento HT-04 non creato");
            return;
        }
        Files.writeString(base.resolve(HT04_FILE), """
                Server dei backup notturni
                --------------------------
                Host:      srv-backup-01
                Accesso:   SSH, porta 22
                Utente:    svc-backup
                Password:  %s

                Account di servizio del job di backup: non usarlo per altro.
                """.formatted(ht04Password));
    }
}
