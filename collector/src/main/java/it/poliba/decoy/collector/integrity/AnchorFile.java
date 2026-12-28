package it.poliba.decoy.collector.integrity;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * File delle ancore, FUORI dal database: ogni riga dice "a quest'ora l'evento N aveva impronta H".
 * Si scrive solo in coda, su un volume che nel laboratorio monta solo il collettore: chi prende
 * il database può rifare tutta la catena, ma non le ancore già scritte.
 *
 * <p>Due tipi di riga: {@code anchor} e {@code retention}. La seconda dice fino a dove la
 * conservazione ha cancellato: la catena rimasta deve cominciare proprio da quell'impronta.
 */
@Component
public class AnchorFile {

    public static final String FILE_NAME = "anchors.jsonl";
    static final String ANCHOR = "anchor";
    static final String RETENTION = "retention";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Una riga del file. */
    record Line(String type, Instant at, long seq, String hash) {
    }

    private final Path file;

    public AnchorFile(@Value("${decoy.integrity.anchor-dir:/anchors}") String dir) {
        this.file = Path.of(dir, FILE_NAME);
    }

    /** La cartella deve esistere già (è il volume): crearla nasconderebbe un volume non montato. */
    boolean available() {
        return Files.isWritable(file.toAbsolutePath().getParent());
    }

    /** Tutte le righe; vuoto se il file non c'è ancora. Una riga illeggibile è un errore, non si salta. */
    List<Line> read() {
        if (!Files.exists(file)) {
            return List.of();
        }
        List<Line> lines = new ArrayList<>();
        try {
            for (String s : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (!s.isBlank()) {
                    JsonNode n = JSON.readTree(s);
                    lines.add(new Line(n.get("type").asString(), Instant.parse(n.get("at").asString()),
                            n.get("seq").asLong(), n.get("hash").asString()));
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("file delle ancore non leggibile alla riga " + (lines.size() + 1), ex);
        }
        return lines;
    }

    /** Aggiunge una riga e aspetta che sia sul disco. */
    void append(Line l) {
        String s = JSON.createObjectNode().put("type", l.type()).put("at", l.at().toString())
                .put("seq", l.seq()).put("hash", l.hash()) + "\n";
        try (FileChannel c = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            ByteBuffer b = ByteBuffer.wrap(s.getBytes(StandardCharsets.UTF_8));
            while (b.hasRemaining()) {
                c.write(b);
            }
            c.force(true);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Ultimo evento cancellato dalla conservazione, 0 se non ha mai cancellato nulla. */
    static long base(List<Line> lines) {
        return lines.stream().filter(l -> l.type().equals(RETENTION)).mapToLong(Line::seq).max().orElse(0);
    }
}
