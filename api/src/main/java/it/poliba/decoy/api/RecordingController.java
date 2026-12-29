package it.poliba.decoy.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
  
@RestController
public class RecordingController {
public record Frame(double time, String type, String text) {}

    private static final Pattern NAME = Pattern.compile("[0-9a-f-]{36}\\.cast");
    private static final long MAX_BYTES = 5_000_000;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final Path dir;

    public RecordingController(@Value("${decoy.recordings-dir}") Path dir) {
        this.dir = dir;
    }

    @GetMapping("/api/recordings/{name:.+}")
    public List<Frame> replay(@PathVariable String name) throws IOException {
        if (!NAME.matcher(name).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        Path file = dir.resolve(name);
        if (!Files.isRegularFile(file)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        if (Files.size(file) > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
        }
        var input = new TerminalSanitizer();
        var output = new TerminalSanitizer();
        List<Frame> frames = new ArrayList<>();
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        if (!lines.isEmpty()) {
            addCommand(lines.get(0), frames);
        }
        for (String line : lines) {
            if (!line.startsWith("[")) {
                continue;
            }
            try {
                JsonNode n = JSON.readTree(line);
                // [tempo, "i"|"o", testo]: una riga con un'altra forma (scritta da chi controlla
                // l'esca o troncata) si salta, invece di far fallire tutta la richiesta
                if (!n.isArray() || n.size() < 3 || !n.get(0).isNumber() || !n.get(1).isString()
                        || !n.get(2).isString()) {
                    continue;
                }
                String type = n.get(1).asString();
                if (type.equals("i") || type.equals("o")) {
                    String text = (type.equals("i") ? input : output).clean(n.get(2).asString());
                    if (!text.isEmpty()) {
                        frames.add(new Frame(n.get(0).asDouble(), type, text));
                    }
                }
            } catch (JacksonException e) {
                // ultima riga ancora in scrittura: si salta
            }
        }
              return frames;
    }

    /**
     * Con {@code ssh utente@host "comando"} non c'è input digitato: il proxy scrive il comando
     * nell'intestazione, che è sempre la prima riga. Diventa il primo elemento, di tipo "c".
     */
    private static void addCommand(String header, List<Frame> frames) {
        try {
            JsonNode command = JSON.readTree(header).path("command");
            String text = command.isString() ? new TerminalSanitizer().clean(command.asString()) : "";
            if (!text.isBlank()) {
                frames.add(new Frame(0, "c", text));
            }
        } catch (JacksonException e) {
            // intestazione ancora in scrittura: si mostrano solo gli eventi
        }
    }
}
