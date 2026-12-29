package it.poliba.decoy.collector.adapter;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Esca SSH: righe di events.jsonl scritte dal proxy SSH (SessionEvents), FUORI dall'esca
 * ({"ts","type","conn","src_ip","client_version","username","details"}).
 *
 * <ul>
 *   <li>{@code ssh.connection.open} / {@code ssh.connection.close}: {@code ssh_session_state} con stato
 *       "connessione", "terminata" o "timeout" (RF24);
 *   <li>{@code ssh.auth.failed}: {@code login_attempt};
 *   <li>{@code ssh.auth.success}: {@code login_success}; se l'utente è un account honeytoken
 *       (RF4, per esempio svc-backup con HT-04), {@code honeytoken_used} con il token e il posto in
 *       cui era stato piazzato (catalogo);
 *   <li>{@code ssh.session.open} / {@code ssh.session.close}: {@code ssh_session_state}, con lo
 *       stato ("aperta"/"chiusa") e il nome della registrazione .cast;
 *   <li>{@code ssh.input} / {@code ssh.output} (RF31): {@code ssh_command}, durante la sessione;
 *       nel payload {@code stream} ("input" = riga digitata, "output" = testo dell'esca),
 *       {@code seq} (ordine nella sessione) e {@code text}. Il proxy nasconde la riga digitata
 *       dopo una richiesta di password.
 * </ul>
 * La registrazione .cast resta la copia fedele del terminale (decisione #1). session_id = identificativo della connessione: login, shell e
 * chiusura della stessa connessione restano collegati.
 */
@Component
public class SshAdapter implements LogAdapter {

    /** Tecnica MITRE ATT&CK "Command and Scripting Interpreter: Unix Shell". */
    static final String SHELL = "T1059.004";

    private final Map<String, String> honeytokenUsers;
    private final HoneytokenCatalog catalog;

    /** Senza account honeytoken (prove dell'adattatore). */
    public SshAdapter() {
        this(new SshHoneytokenUsers(), id -> Optional.empty());
    }

    @Autowired
    public SshAdapter(SshHoneytokenUsers users, HoneytokenCatalog catalog) {
        this.honeytokenUsers = users.getHoneytokenUsers();
        this.catalog = catalog;
    }

    @Override
    public String trapType() {
        return "ssh";
    }

    @Override
    public Optional<ObjectNode> translate(String line) {
        JsonNode n = Events.parseObject(line);
        String type = Events.text(n, "type");
        if (type.equals("ssh.heartbeat")) {
            return Optional.empty(); // l'esca è viva (RF12): non è un'azione dell'attaccante
        }
        String state = null;
        String eventType = switch (type) {
            case "ssh.connection.open" -> {
                state = "connessione";
                yield "ssh_session_state";
            }
            case "ssh.connection.close" -> {
                state = "timeout".equals(n.path("details").path("reason").asString("")) ? "timeout" : "terminata";
                yield "ssh_session_state";
            }
            case "ssh.auth.failed" -> "login_attempt";
            case "ssh.auth.success" -> "login_success";
            case "ssh.session.open" -> {
                state = "aperta";
                yield "ssh_session_state";
            }
            case "ssh.session.close" -> {
                state = "chiusa";
                yield "ssh_session_state";
            }
            case "ssh.input", "ssh.output" -> "ssh_command";
            default -> throw new BadLineException("tipo di evento ssh sconosciuto: " + type);
        };
        String ts;
        try {
            ts = Instant.parse(Events.text(n, "ts")).toString();
        } catch (DateTimeParseException ex) {
            throw new BadLineException("ts non è una data ISO-8601");
        }
        JsonNode details = n.get("details");
        if (details == null || !details.isObject()) {
            throw new BadLineException("campo mancante: details");
        }

        String username = Events.optText(n, "username");
        String tokenId = eventType.equals("login_success") && username != null ? honeytokenUsers.get(username) : null;
        // un token revocato non è più un honeytoken, ma chi è entrato con quella password resta un
        // fatto da registrare (come in DbAdapter)
        String location = tokenId == null ? null : catalog.location(tokenId).orElse(null);
        String revokedId = location == null ? tokenId : null;
        if (location != null) {
            eventType = "honeytoken_used";
        }
        ObjectNode e = Events.event(ts, eventType, Events.text(n, "src_ip"));
        e.put("session_id", Events.text(n, "conn"));
        if (location != null) {
            ObjectNode ht = e.putObject("honeytoken");
            ht.put("token_id", tokenId);
            ht.put("location", location);
        }
        e.set("fingerprint", Events.fingerprint(null, Events.optText(n, "client_version")));
        ObjectNode payload = ((ObjectNode) details).deepCopy();
        payload.put("username", username);
        if (state != null) {
            payload.put("state", state);
        }
        payload.put("source_type", type);
        if (revokedId != null) {
            payload.put("honeytoken_revoked", revokedId);
        }
        // RF10: un comando nella shell è una tecnica anche quando non legge un honeytoken
        if (type.equals("ssh.input") || type.equals("ssh.session.open") && Events.optText(details, "command") != null) {
            e.put("mitre_technique", SHELL);
        }
        e.set("payload", payload);
        return Optional.of(e);
    }
}
