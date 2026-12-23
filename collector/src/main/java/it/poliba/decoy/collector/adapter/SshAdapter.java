package it.poliba.decoy.collector.adapter;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Esca SSH: righe di events.jsonl scritte dal proxy SSH (SessionEvents), FUORI dall'esca
 * ({"ts","type","conn","src_ip","client_version","username","details"}).
 *
 * <ul>
 *   <li>{@code ssh.auth.failed}: {@code login_attempt};
 *   <li>{@code ssh.auth.success}: {@code login_success};
 *   <li>{@code ssh.session.open} / {@code ssh.session.close}: {@code ssh_session_state}, con lo
 *       stato ("aperta"/"chiusa") e il nome della registrazione .cast.
 * </ul>
 * I comandi non vengono estratti: si registra il flusso del terminale (decisione #1), che si
 * rilegge dalla registrazione. session_id = identificativo della connessione: login, shell e
 * chiusura della stessa connessione restano collegati.
 */
@Component
public class SshAdapter implements LogAdapter {

    @Override
    public String trapType() {
        return "ssh";
    }

    @Override
    public Optional<ObjectNode> translate(String line) {
        JsonNode n = Events.parseObject(line);
        String type = Events.text(n, "type");
        String state = null;
        String eventType = switch (type) {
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

        ObjectNode e = Events.event(ts, eventType, Events.text(n, "src_ip"));
        e.put("session_id", Events.text(n, "conn"));
        e.set("fingerprint", Events.fingerprint(null, Events.optText(n, "client_version")));
        ObjectNode payload = ((ObjectNode) details).deepCopy();
        payload.put("username", Events.optText(n, "username"));
        if (state != null) {
            payload.put("state", state);
        }
        payload.put("source_type", type);
        e.set("payload", payload);
        return Optional.of(e);
    }
}
