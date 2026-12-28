package it.poliba.decoy.sshproxy;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import tools.jackson.databind.json.JsonMapper;

/**
 * Scrive una sessione SSH nel formato asciicast v2.
 *
 * <p>Il file ha una riga di intestazione JSON e poi una riga per evento: {@code [secondi, tipo,
 * dati]}, dove tipo è "o" (output verso l'attaccante), "i" (input digitato dall'attaccante) o "r"
 * (ridimensionamento del terminale). Ogni evento viene scritto e svuotato su disco subito, così
 * anche se il proxy viene interrotto la registrazione fino a quel momento esiste.
 *
 * <p>Il nome del file è l'UUID della sessione: lo username è scelto dall'attaccante e non deve mai
 * finire in un percorso (potrebbe contenere "../").
 *
 * <p>I metodi sono {@code synchronized} perché input e output arrivano da thread diversi.
 */
final class AsciicastWriter implements Closeable {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Path file;
    private final BufferedWriter out;
    private final LongSupplier nanoClock;
    private final long startNanos;
    private final Utf8StreamDecoder inputDecoder = new Utf8StreamDecoder();
    private final Utf8StreamDecoder outputDecoder = new Utf8StreamDecoder();
    private final Utf8StreamDecoder errorDecoder = new Utf8StreamDecoder();
    private final LiveTranscript live;

    private AsciicastWriter(Path file, BufferedWriter out, LongSupplier nanoClock, LiveTranscript live) {
        this.file = file;
        this.out = out;
        this.nanoClock = nanoClock;
        this.startNanos = nanoClock.getAsLong();
        this.live = live;
    }

    /**
     * Crea il file {@code <dir>/<sessionId>.cast} e scrive l'intestazione.
     *
     * @param nanoClock orologio in nanosecondi (in produzione {@code System::nanoTime}); nei test
     *     un orologio finto rende i tempi prevedibili
     */
    static AsciicastWriter create(Path dir, SessionMetadata meta, LongSupplier nanoClock)
            throws IOException {
        return create(dir, meta, nanoClock, null);
    }

    /**
     * Come {@link #create(Path, SessionMetadata, LongSupplier)}, e in più passa il testo decodificato
     * di input e output alla trascrizione dal vivo (RF31), se non è null.
     */
    static AsciicastWriter create(Path dir, SessionMetadata meta, LongSupplier nanoClock,
            LiveTranscript live) throws IOException {
        Path file = dir.resolve(meta.sessionId() + ".cast");
        BufferedWriter out =
                Files.newBufferedWriter(
                        file, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        AsciicastWriter w = new AsciicastWriter(file, out, nanoClock, live);
        try {
            w.writeLine(header(meta));
        } catch (IOException | RuntimeException e) {
            out.close();
            throw e;
        }
        return w;
    }

    private static Map<String, Object> header(SessionMetadata meta) {
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("SHELL", "/bin/bash");
        if (meta.term() != null) {
            env.put("TERM", meta.term());
        }
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("version", 2);
        h.put("width", meta.width());
        h.put("height", meta.height());
        h.put("timestamp", meta.startEpochSeconds());
        h.put("title", meta.username() + "@" + meta.clientAddress() + " " + meta.sessionId());
        h.put("env", env);
        if (meta.command() != null) {
            h.put("command", meta.command());
        }
        return h;
    }

    Path file() {
        return file;
    }

    synchronized void output(byte[] buf, int off, int len) throws IOException {
        String text = outputDecoder.decode(buf, off, len);
        if (live != null) {
            live.output(text);
        }
        event("o", text);
    }

    /**
     * Output di errore (stderr) dell'esca. asciicast ha un solo tipo di output ("o"), ma stderr ha
     * un suo decoder: i suoi byte non devono mescolarsi con un carattere spezzato di stdout.
     */
    synchronized void error(byte[] buf, int off, int len) throws IOException {
        String text = errorDecoder.decode(buf, off, len);
        if (live != null) {
            live.output(text);
        }
        event("o", text);
    }

    synchronized void input(byte[] buf, int off, int len) throws IOException {
        String text = inputDecoder.decode(buf, off, len);
        if (live != null) {
            live.input(text);
        }
        event("i", text);
    }

    synchronized void resize(int cols, int rows) throws IOException {
        event("r", cols + "x" + rows);
    }

    private void event(String type, String data) throws IOException {
        if (data.isEmpty()) {
            return;
        }
        double seconds = (nanoClock.getAsLong() - startNanos) / 1_000_000_000.0;
        writeLine(List.of(seconds, type, data));
    }

    private void writeLine(Object value) throws IOException {
        // Jackson scrive i caratteri di controllo (ESC, \r, \n...) come sequenze \\uXXXX:
        // ogni evento resta su una sola riga e il file non contiene byte di controllo grezzi.
        out.write(JSON.writeValueAsString(value));
        out.write('\n');
        out.flush();
    }

    @Override
    public synchronized void close() throws IOException {
        out.close();
    }
}
