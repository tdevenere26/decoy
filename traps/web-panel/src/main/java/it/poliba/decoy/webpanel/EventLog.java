package it.poliba.decoy.webpanel;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * Scrive gli eventi del pannello in un file "JSON lines": una riga = un evento.
 *
 * <p>Il file sta su un volume che in futuro leggerà Fluent Bit (passo 8). Jackson scrive i
 * caratteri di controllo come \\n, \\u001b...: un attaccante che mette un "a capo" nella ricerca non
 * può creare righe (eventi) finte. I valori più lunghi di {@link #MAX_VALUE_CHARS} vengono
 * tagliati, così un input enorme non riempie il disco.
 */
class EventLog {

    static final int MAX_VALUE_CHARS = 2000;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Path file;
    private final String trap;
    private final Clock clock;

    EventLog(Path file, String trap, Clock clock) {
        this.file = file;
        this.trap = trap;
        this.clock = clock;
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
        } catch (IOException e) {
            throw new UncheckedIOException("cartella eventi non creabile: " + file, e);
        }
    }

    synchronized void write(TrapEvent type, String srcIp, Map<String, ?> details) {
        Map<String, Object> d = new LinkedHashMap<>();
        details.forEach((k, v) -> {
            String s = String.valueOf(v);
            if (s.length() > MAX_VALUE_CHARS) {
                d.put(k, s.substring(0, MAX_VALUE_CHARS));
                d.put(k + "_truncated", true);
            } else {
                d.put(k, v);
            }
        });
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("ts", Instant.now(clock).toString());
        e.put("trap", trap);
        e.put("type", type.code());
        e.put("src_ip", srcIp);
        e.put("details", d);
        try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            w.write(JSON.writeValueAsString(e));
            w.write('\n');
        } catch (IOException ex) {
            // un evento perso non deve far cadere il pannello: lo si segnala nel log del container
            System.err.println("evento non scritto: " + ex);
        }
    }
}
