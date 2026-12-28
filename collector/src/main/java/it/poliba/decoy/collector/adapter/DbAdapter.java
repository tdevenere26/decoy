package it.poliba.decoy.collector.adapter;

import it.poliba.decoy.collector.CollectorProperties;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Database esca: righe del log "jsonlog" di PostgreSQL (log_connections=on).
 *
 * <ul>
 *   <li>"connection authorized" con il ruolo di un honeytoken: {@code honeytoken_used};
 *   <li>"connection authorized" con un altro ruolo, o con un honeytoken revocato (scritto in
 *       {@code honeytoken_revoked}): {@code db_connection};
 *   <li>autenticazione fallita (FATAL 28P01, ruolo inesistente 28000): {@code login_attempt}.
 * </ul>
 * "connection authorized" lo scrive PostgreSQL solo DOPO un login riuscito: un attaccante che
 * prova un nome utente qualsiasi non può produrre un uso di honeytoken finto.
 * Le connessioni locali (inizializzazione del database) e quelle del pannello web (ruolo
 * panel_app, traffico dell'esca stessa) non sono eventi. Le altre righe (comandi SQL,
 * disconnessioni) per ora non diventano eventi.
 */
@Component
public class DbAdapter implements LogAdapter {

    private static final DateTimeFormatter PG_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS z");
    private static final Set<String> FAILED_LOGIN_CODES = Set.of("28P01", "28000");

    private final Map<String, String> honeytokenRoles;
    private final Set<String> ignoredRoles;
    private final HoneytokenCatalog catalog;

    public DbAdapter(CollectorProperties props, HoneytokenCatalog catalog) {
        this.honeytokenRoles = props.dbHoneytokenRoles();
        this.ignoredRoles = props.dbIgnoredRoles();
        this.catalog = catalog;
    }

    @Override
    public String trapType() {
        return "db";
    }

    @Override
    public Optional<ObjectNode> translate(String line) {
        JsonNode n = Events.parseObject(line);
        String message = Events.text(n, "message");
        String host = Events.optText(n, "remote_host");
        String role = Events.optText(n, "user");
        if (host == null || host.equals("[local]") || (role != null && ignoredRoles.contains(role))) {
            return Optional.empty();
        }

        boolean authorized = message.startsWith("connection authorized:");
        boolean failed = "FATAL".equals(Events.optText(n, "error_severity"))
                && FAILED_LOGIN_CODES.contains(Events.optText(n, "state_code"));
        if (!authorized && !failed) {
            return Optional.empty();
        }

        String tokenId = authorized && role != null ? honeytokenRoles.get(role) : null;
        // un token revocato (o tolto dal catalogo) non è più un honeytoken, ma chi è entrato con quella
        // password resta un fatto da registrare
        String location = tokenId == null ? null : catalog.location(tokenId).orElse(null);
        String revokedId = location == null ? tokenId : null;
        if (location == null) {
            tokenId = null;
        }
        String eventType = failed ? "login_attempt" : tokenId != null ? "honeytoken_used" : "db_connection";
        ObjectNode e = Events.event(timestamp(Events.text(n, "timestamp")), eventType, host);
        String pgSession = Events.optText(n, "session_id");
        if (pgSession != null) {
            e.put("session_id", "db-" + pgSession);
        }
        if (tokenId != null) {
            ObjectNode ht = e.putObject("honeytoken");
            ht.put("token_id", tokenId);
            ht.put("location", location);
        }
        e.set("fingerprint", Events.fingerprint(null, null));
        ObjectNode payload = e.putObject("payload");
        payload.put("database", Events.optText(n, "dbname"));
        payload.put("role", role);
        payload.put("authenticated", authorized);
        if (revokedId != null) {
            payload.put("honeytoken_revoked", revokedId);
        }
        if (failed) {
            payload.put("state_code", Events.optText(n, "state_code"));
        }
        return Optional.of(e);
    }

    private static String timestamp(String pg) {
        try {
            return ZonedDateTime.parse(pg, PG_TIME).toInstant().toString();
        } catch (DateTimeParseException ex) {
            throw new BadLineException("timestamp di PostgreSQL non leggibile");
        }
    }
}
