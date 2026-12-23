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
     * Regola per riconoscere una SQL injection nella ricerca: apici, commenti o separatori SQL,
     * oppure parole chiave SQL come parole intere. Una ricerca normale ("Rossi", "via Roma 3")
     * non le contiene.
     */
    private static final Pattern SQL_INJECTION = Pattern.compile(
            "['\";]|--|/\\*|(?i)\\b(union|select|insert|update|delete|drop|sleep|benchmark|pg_sleep)\\b");

    @Override
    public String trapType() {
        return "web";
    }

    @Override
    public Optional<ObjectNode> translate(String line) {
        JsonNode n = Events.parseObject(line);
        String type = Events.text(n, "type");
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
        }

        ObjectNode e = Events.event(ts, eventType, Events.text(n, "src_ip"));
        e.set("fingerprint", Events.fingerprint(Events.optText(n, "user_agent"), null));
        ObjectNode payload = ((ObjectNode) details).deepCopy();
        payload.put("source_type", type);
        e.set("payload", payload);
        return Optional.of(e);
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
