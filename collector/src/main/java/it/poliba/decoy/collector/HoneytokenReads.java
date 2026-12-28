package it.poliba.decoy.collector;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Riconosce chi LEGGE il posto dove è nascosto un honeytoken, prima ancora che lo usi.
 *
 * <p>I posti vengono dal catalogo ({@code honeytokens.placed_in}, "trappola:posto", solo token non
 * revocati): per un honeytoken nuovo basta la riga nel catalogo. L'evento mantiene il suo tipo e
 * prende {@code payload.honeytoken_read = "HT-k"}; la tecnica diventa T1552.001 (credenziali in un
 * file), tranne per il clone di un repository, che resta T1213.003.
 * <ul>
 *   <li>web: download riuscito del documento;
 *   <li>ssh: comando che contiene il percorso del file. L'esito del comando non si conosce ancora
 *       quando la sessione si apre: se l'evento lo riporta (exit) e non è 0, non è una lettura.
 *       Dentro una shell interattiva vale la riga digitata, se il proxy la invia (stream "input",
 *       RF31); l'output non conta, il percorso potrebbe scriverlo l'esca;
 *   <li>git: pagina (o API) del repository con stato 200, oppure clone.
 * </ul>
 * Se nello stesso posto ci sono più honeytoken l'evento riporta il primo; la correlazione
 * considera letti anche gli altri.
 */
@Component
public class HoneytokenReads {

    /** Tecnica MITRE ATT&CK "Unsecured Credentials: Credentials In Files". */
    public static final String TECHNIQUE = "T1552.001";
    static final String FIELD = "honeytoken_read";

    /** Un honeytoken e il suo posto dentro la trappola (la parte di placed_in dopo i due punti). */
    record Place(String tokenId, String path) {
    }

    private final JdbcClient db;

    public HoneytokenReads(JdbcClient db) {
        this.db = db;
    }

    /** Posti di una trappola con un honeytoken valido adesso. */
    List<Place> placesOf(String trapId) {
        return db.sql("""
                SELECT honeytoken_id, substr(placed_in, strpos(placed_in, ':') + 1) FROM honeytokens
                WHERE NOT revoked AND split_part(placed_in, ':', 1) = ? AND strpos(placed_in, ':') > 0
                ORDER BY honeytoken_id""")
                .param(trapId)
                .query((rs, i) -> new Place(rs.getString(1), rs.getString(2)))
                .list();
    }

    /** Segna l'evento se ha letto uno dei posti. Il campo lo scrive solo il collettore. */
    static void mark(ObjectNode event, String trapType, List<Place> places) {
        if (!(event.get("payload") instanceof ObjectNode payload)) {
            return;
        }
        payload.remove(FIELD);
        for (Place p : places) {
            if (!p.path().isBlank() && reads(payload, trapType, p.path())) {
                payload.put(FIELD, p.tokenId());
                if (!"git_access".equals(event.path("event_type").asString(""))) {
                    event.put("mitre_technique", TECHNIQUE);
                }
                return;
            }
        }
    }

    private static boolean reads(ObjectNode payload, String trapType, String place) {
        return switch (trapType) {
            case "web" -> "web.download".equals(text(payload, "source_type"))
                    && payload.path("found").asBoolean(false) && !payload.path("blocked").asBoolean(false)
                    && endsWithPath(text(payload, "path"), place);
            case "ssh" -> payload.path("exit").asInt(0) == 0 && (mentions(text(payload, "command"), place)
                    || "input".equals(text(payload, "stream")) && mentions(text(payload, "text"), place));
            case "git" -> "GET".equals(text(payload, "method")) && payload.path("status").asInt(0) == 200
                    && !"push".equals(text(payload, "action")) && insideRepository(text(payload, "path"), place);
            default -> false;
        };
    }

    /** /srv/documenti/x.txt finisce con /documenti/x.txt, anche se scritto con "." e "..". */
    private static boolean endsWithPath(String path, String place) {
        if (path == null) {
            return false;
        }
        try {
            return Path.of(path).normalize().endsWith(place.startsWith("/") ? place.substring(1) : place);
        } catch (InvalidPathException ex) {
            return false;
        }
    }

    /** Il percorso compare nel comando per intero: né dentro uno più lungo, né come inizio di un altro nome. */
    private static boolean mentions(String command, String place) {
        return command != null && Pattern.compile("(?<![\\w./-])" + Pattern.quote(place) + "(?![\\w-]|\\.\\w)")
                .matcher(command.replaceAll("/(?:\\.?/)+", "/")).find();
    }

    /** Pagina dentro il repository "proprietario/nome". Gitea non distingue maiuscole e minuscole. */
    private static boolean insideRepository(String uri, String repository) {
        if (uri == null) {
            return false;
        }
        String path = uri.contains("?") ? uri.substring(0, uri.indexOf('?')) : uri;
        try {
            path = URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        String p = path.toLowerCase(Locale.ROOT).replaceFirst("^/api/v1/repos/", "/");
        String repo = "/" + repository.toLowerCase(Locale.ROOT);
        return p.equals(repo) || p.startsWith(repo + "/") || p.startsWith(repo + ".git/");
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v != null && v.isString() ? v.asString() : null;
    }
}
