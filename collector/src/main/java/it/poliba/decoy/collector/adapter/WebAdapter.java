package it.poliba.decoy.collector.adapter;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Pannello web esca: righe di events.jsonl scritte da EventLog del pannello
 * ({"ts","trap","type","src_ip","user_agent","details"}).
 *
 * <p>Il campo "trap" della riga NON viene usato: l'origine la decide il token (RS3).
 */
@Component
public class WebAdapter implements LogAdapter {

    private static final Map<String, String> SIMPLE_TYPES = Map.of(
            "web.login.success", "login_success",
            "web.login.failed", "login_attempt",
            "web.logout", "logout",
            "web.page.view", "page_view",
            "web.page.notfound", "recon_404",
            "web.access.denied", "auth_denied");

    /**
     * Regola per riconoscere una SQL injection nella ricerca e nell'utente del login. L'apostrofo da solo non basta: "D'Amico"
     * e "L'Aquila" sono ricerche normali. È sospetto quando non sta tra due lettere (spaiato in
     * fondo, prima di uno spazio, di un numero...), quando ce ne sono due nella stessa parola, o
     * quando tra due apostrofi c'è una parola SQL. Le parole chiave contano solo dentro una
     * costruzione SQL ("union select", "drop table", "sleep("...) oppure da sole e tutte maiuscole:
     * "Select Srl" e "Union Food" sono nomi di aziende. Limite: un solo apostrofo tra due lettere
     * ("a'b") usato come sonda non si distingue da un cognome.
     */
    private static final Pattern SQL_INJECTION = Pattern.compile(
            "[\";]|--|/\\*|(?<!\\p{L})'|'(?!\\p{L})|'\\p{L}++'"
            + "|(?i:'[^']*\\b(?:or|and|like|ilike|union|select|having)\\b[^']*')"
            + "|(?i:\\bunion\\b[\\s(]+(?:(?:all|distinct)\\b[\\s(]*)?select\\b|\\bselect\\s[^']{1,200}?\\sfrom\\b"
            + "|\\bselect\\s*[\\d*@(]|\\binsert\\s+into\\b|\\bupdate\\s+\\S+\\s+set\\b|\\bdelete\\s+from\\b"
            + "|\\bdrop\\s+(?:table|database|schema|view|role|user)\\b|\\b(?:pg_sleep|sleep|benchmark)\\s*\\()"
            + "|^\\s*(?:UNION|SELECT|INSERT|UPDATE|DELETE|DROP)\\s*$");

    @Override
    public String trapType() {
        return "web";
    }

    @Override
    public Optional<ObjectNode> translate(String line) {
        JsonNode n = Events.parseObject(line);
        String type = Events.text(n, "type");
        if (type.equals("web.heartbeat")) {
            return Optional.empty(); // il pannello è vivo (RF12): non è un'azione dell'attaccante
        }
        String ts = Events.text(n, "ts");
        try {
            ts = Instant.parse(ts).toString();
        } catch (DateTimeParseException ex) {
            throw new BadLineException("ts non è una data ISO-8601");
        }
        JsonNode details = n.get("details");
        if (details == null || !details.isObject()) {
            throw new BadLineException("campo mancante: details");
        }

        String eventType = SIMPLE_TYPES.get(type);
        if (eventType == null) {
            eventType = switch (type) {
                case "web.search" -> isSqlInjection(Events.optText(details, "q")) ? "sql_injection" : "page_view";
                case "web.download" -> isTraversal(details) ? "path_traversal" : "page_view";
                default -> throw new BadLineException("tipo di evento web sconosciuto: " + type);
            };
        } else if (type.startsWith("web.login.") && isLoginInjection(details)) {
            eventType = "sql_injection"; // RF27: anche il login del pannello è vulnerabile
        }

        ObjectNode e = Events.event(ts, eventType, Events.text(n, "src_ip"));
        e.set("fingerprint", Events.fingerprint(Events.optText(n, "user_agent"), null));
        ObjectNode payload = ((ObjectNode) details).deepCopy();
        payload.put("source_type", type);
        e.set("payload", payload);
        return Optional.of(e);
    }

    /**
     * SQL injection nel login: dal testo dell'utente, oppure segnalata dal pannello per la password,
     * di cui non arriva mai il testo (RS17).
     */
    private static boolean isLoginInjection(JsonNode details) {
        JsonNode inPassword = details.get("password_injection");
        return (inPassword != null && inPassword.asBoolean())
                || isSqlInjection(Events.optText(details, "username"));
    }

    static boolean isSqlInjection(String q) {
        return q != null && SQL_INJECTION.matcher(q).find();
    }

    /** Il nome chiesto esce dalla cartella documenti, oppure il pannello l'ha bloccato. */
    private static boolean isTraversal(JsonNode details) {
        String nome = Events.optText(details, "nome");
        JsonNode blocked = details.get("blocked");
        return (blocked != null && blocked.asBoolean())
                || (nome != null && (nome.contains("..") || nome.startsWith("/")));
    }
}
