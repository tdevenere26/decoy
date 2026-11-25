package it.poliba.decoy.sshproxy;

import java.util.UUID;

/**
 * Dati di una sessione registrata, scritti nell'intestazione del file .cast.
 *
 * @param sessionId identificativo casuale: diventa il nome del file
 * @param username nome usato dall'attaccante (scelto da lui: mai usarlo in un percorso)
 * @param clientAddress indirizzo IP da cui arriva la connessione
 * @param startEpochSeconds istante di inizio, in secondi dal 1/1/1970 (UTC)
 * @param width colonne del terminale (80 se l'attaccante non ha chiesto un terminale)
 * @param height righe del terminale (24 se l'attaccante non ha chiesto un terminale)
 * @param term tipo di terminale, per esempio xterm-256color (può essere null)
 * @param command comando eseguito con "ssh host comando"; null per una shell interattiva
 */
record SessionMetadata(
        UUID sessionId,
        String username,
        String clientAddress,
        long startEpochSeconds,
        int width,
        int height,
        String term,
        String command) {}
