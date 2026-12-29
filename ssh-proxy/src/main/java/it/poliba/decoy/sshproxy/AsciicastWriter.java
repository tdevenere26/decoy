package it.poliba.decoy.sshproxy;

import it.poliba.decoy.common.CredentialText;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Scrive una sessione SSH nel formato asciicast v2.
 *
 * <p>Il file ha una riga di intestazione JSON e poi una riga per evento: {@code [secondi, tipo,
 * dati]}, dove tipo è "o" (output verso l'attaccante), "i" (input digitato dall'attaccante) o "r"
 * (ridimensionamento del terminale). Ogni riga finita viene scritta e svuotata su disco subito, così
 * anche se il proxy viene interrotto la registrazione fino a quel momento esiste. La riga ancora
 * aperta aspetta in {@link RecordingBuffer}: sul disco non arrivano credenziali vere (RS17).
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
    private final PasswordPrompt prompt = new PasswordPrompt();
    private final RecordingBuffer buffer;
    private boolean lineStarted;
    private boolean secret;
    private boolean closed;

    private AsciicastWriter(Path file, BufferedWriter out, LongSupplier nanoClock, LiveTranscript live,
            Predicate<String> honeytoken) {
        this.file = file;
        this.out = out;
        this.nanoClock = nanoClock;
        this.startNanos = nanoClock.getAsLong();
        this.live = live;
        this.buffer = new RecordingBuffer(
                (seconds, type, data) -> writeLine(List.of(seconds, type, data)), honeytoken);
    }

    /**
     * Crea il file {@code <dir>/<sessionId>.cast} e scrive l'intestazione.
     *
     * @param nanoClock orologio in nanosecondi (in produzione {@code System::nanoTime}); nei test
     *     un orologio finto rende i tempi prevedibili
     */
    static AsciicastWriter create(Path dir, SessionMetadata meta, LongSupplier nanoClock)
            throws IOException {
        return create(dir, meta, nanoClock, null, Honeytokens.NONE);
    }

    /**
     * Come {@link #create(Path, SessionMetadata, LongSupplier)}, e in più passa il testo decodificato
     * di input e output alla trascrizione dal vivo (RF31), se non è null.
     *
     * @param honeytoken valori che restano leggibili
     */
    static AsciicastWriter create(Path dir, SessionMetadata meta, LongSupplier nanoClock,
            LiveTranscript live, Predicate<String> honeytoken) throws IOException {
        Path file = dir.resolve(meta.sessionId() + ".cast");
        BufferedWriter out =
                Files.newBufferedWriter(
                        file, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        AsciicastWriter w = new AsciicastWriter(file, out, nanoClock, live, honeytoken);
        try {
            w.writeLine(header(meta, honeytoken));
        } catch (IOException | RuntimeException e) {
            out.close();
            throw e;
        }
        return w;
    }

    private static Map<String, Object> header(SessionMetadata meta, Predicate<String> honeytoken) {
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
            h.put("command", CredentialText.hide(meta.command(), honeytoken));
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
        outputEvent(buffer.output, text);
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
        outputEvent(buffer.error, text);
    }

    synchronized void input(byte[] buf, int off, int len) throws IOException {
        String text = inputDecoder.decode(buf, off, len);
        if (text.isEmpty()) {
            return;
        }
        if (live != null) {
            live.input(text);
        }
        buffer.add(seconds(), buffer.input, "i", text, typedSecrets(text));
    }

    synchronized void resize(int cols, int rows) throws IOException {
        buffer.add(seconds(), "r", cols + "x" + rows);
    }

    private void outputEvent(RecordingBuffer.Channel channel, String text) throws IOException {
        if (text.isEmpty()) {
            return;
        }
        prompt.output(text);
        buffer.add(seconds(), channel, "o", text, new BitSet());
    }

    /** I caratteri digitati in risposta a una richiesta di password. */
    private BitSet typedSecrets(String text) {
        BitSet hidden = new BitSet();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean end = c == '\r' || c == '\n';
            if (!lineStarted) {
                lineStarted = true;
                secret = prompt.isAsking();
            }
            hidden.set(i, secret && !end);
            if (end || c == '\u0003') { // Invio o Ctrl-C
                lineStarted = false;
                prompt.answered();
            }
        }
        return hidden;
    }

    private double seconds() {
        return (nanoClock.getAsLong() - startNanos) / 1_000_000_000.0;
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
        if (!closed) {
            closed = true;
            try {
                buffer.flush();
            } finally {
                out.close();
            }
        }
    }
}
