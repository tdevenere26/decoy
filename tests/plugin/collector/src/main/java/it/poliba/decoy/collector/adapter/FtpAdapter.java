package it.poliba.decoy.collector.adapter;

import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Trappola FTP: ogni login fallito diventa un tentativo di accesso; il segno di vita non è un evento. */
@Component
public class FtpAdapter implements LogAdapter {

    @Override
    public String trapType() {
        return "ftp";
    }

    @Override
    public Optional<ObjectNode> translate(String line) {
        JsonNode n = Events.parseObject(line);
        return switch (Events.text(n, "type")) {
            case "alive" -> Optional.empty();
            case "login_failed" -> {
                ObjectNode e = Events.event(Events.text(n, "ts"), "login_attempt", Events.text(n, "ip"));
                e.putObject("payload").put("username", n.path("user").asString(""));
                yield Optional.of(e);
            }
            default -> throw new BadLineException("tipo di riga sconosciuto");
        };
    }
}
