package it.poliba.decoy.collector;

import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configurazione del collettore (application.properties, valori dall'ambiente).
 *
 * @param tokens token di ogni sorgente, per trap_id ("web-01" -> token). Arrivano dal .env
 *     solo al collettore e a Fluent Bit, mai alle esche. Un token vuoto spegne la sorgente.
 * @param dbHoneytokenRoles ruolo del database esca -> honeytoken che lo apre ("backup" -> "HT-01")
 * @param dbIgnoredRoles ruoli del database esca che sono traffico dell'esca stessa (il pannello web),
 *     non dell'attaccante: le loro connessioni non diventano eventi
 * @param maxBodyBytes dimensione massima di una richiesta /ingest
 * @param maxRecords righe massime per richiesta
 * @param maxLineChars lunghezza massima di una riga di log
 */
@ConfigurationProperties("decoy.collector")
public record CollectorProperties(
        Map<String, String> tokens,
        Map<String, String> dbHoneytokenRoles,
        Set<String> dbIgnoredRoles,
        int maxBodyBytes,
        int maxRecords,
        int maxLineChars) {

    public CollectorProperties {
        tokens = tokens == null ? Map.of() : Map.copyOf(tokens);
        dbHoneytokenRoles = dbHoneytokenRoles == null ? Map.of() : Map.copyOf(dbHoneytokenRoles);
        dbIgnoredRoles = dbIgnoredRoles == null ? Set.of() : Set.copyOf(dbIgnoredRoles);
    }
}
