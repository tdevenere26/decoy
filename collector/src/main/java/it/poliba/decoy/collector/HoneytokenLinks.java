package it.poliba.decoy.collector;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Uso di un honeytoken di tipo "link": un indirizzo che nessuno ha motivo di aprire, per esempio
 * {@code http://intranet.local/<valore>} scritto in un documento.
 *
 * <p>Non serve cambiare le esche: pannello e Gitea scrivono già nel log ogni percorso richiesto,
 * anche se la pagina non esiste. Il collettore confronta l'impronta di ogni parte del percorso
 * con quelle del catalogo (il valore in chiaro non è salvato).
 */
@Component
public class HoneytokenLinks {

    /** Forma dei valori generati da TokenController: 24 byte in base64url. */
    private static final Pattern VALUE = Pattern.compile("(?<![A-Za-z0-9_-])[A-Za-z0-9_-]{32}(?![A-Za-z0-9_-])");

    private final JdbcClient db;

    public HoneytokenLinks(JdbcClient db) {
        this.db = db;
    }

    /** Se il percorso richiesto contiene un link del catalogo, l'evento diventa un uso di honeytoken. */
    void mark(ObjectNode event) {
        JsonNode path = event.path("payload").get("path");
        if (path == null || !path.isString() || !(event.get("payload") instanceof ObjectNode payload)) {
            return;
        }
        List<String> hashes = new ArrayList<>();
        Matcher m = VALUE.matcher(path.asString());
        while (m.find()) {
            hashes.add(TokenRegistry.sha256(m.group()));
        }
        if (hashes.isEmpty()) {
            return;
        }
        db.sql("""
                SELECT honeytoken_id, placed_in FROM honeytokens
                WHERE type = 'link' AND NOT revoked AND value IN (SELECT unnest(?::text[])) LIMIT 1""")
                .param(hashes.toArray(String[]::new))
                .query((rs, i) -> new String[] {rs.getString(1), rs.getString(2)})
                .optional()
                .ifPresent(t -> {
                    payload.put("seen_as", event.path("event_type").asString(""));
                    event.put("event_type", "honeytoken_used");
                    event.putObject("honeytoken").put("token_id", t[0]).put("location", t[1]);
                });
    }
}
