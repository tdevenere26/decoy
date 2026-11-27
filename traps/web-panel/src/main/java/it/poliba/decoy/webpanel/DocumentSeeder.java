package it.poliba.decoy.webpanel;

import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * All'avvio scrive nell'archivio il documento con l'honeytoken HT-01: le credenziali del ruolo
 * "backup" del database esca. Il valore arriva dalla variabile d'ambiente (in futuro dal catalogo
 * honeytoken di Libera), mai dall'immagine. Se qualcuno usa queste credenziali, il log del
 * database lo registra.
 */
@Component
class DocumentSeeder implements ApplicationRunner {

    static final String HT01_FILE = "accesso-db-backup.txt";

    private final Path base;
    private final String ht01Password;

    DocumentSeeder(@Value("${decoy.documents-dir}") String base,
            @Value("${decoy.ht01-password:}") String ht01Password) {
        this.base = Path.of(base);
        this.ht01Password = ht01Password;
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
    }
}
