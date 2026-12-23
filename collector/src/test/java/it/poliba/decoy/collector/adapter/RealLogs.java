package it.poliba.decoy.collector.adapter;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Righe di log VERE, copiate dai volumi delle esche dopo un attacco di prova sul laboratorio
 * (23/12/2026): login, SQL injection, path traversal, uso di HT-01/02/03, clone del Gitea esca,
 * login SSH sbagliato, comando e shell attraverso il proxy SSH.
 * I test degli adattatori le leggono così come le scrivono le esche.
 */
final class RealLogs {

    private RealLogs() {
    }

    static List<String> lines(String name) {
        try (InputStream in = RealLogs.class.getResourceAsStream("/log-reali/" + name)) {
            if (in == null) {
                throw new IllegalStateException("file mancante: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
