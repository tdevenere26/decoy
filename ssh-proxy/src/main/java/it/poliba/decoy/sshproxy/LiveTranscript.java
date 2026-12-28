package it.poliba.decoy.sshproxy;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Trascrizione dal vivo di una sessione SSH (RF31): ogni comando digitato e l'output dell'esca
 * diventano eventi mentre la sessione è ancora aperta, non solo alla fine.
 *
 * <ul>
 *   <li><b>input</b>: una riga per evento, quando l'attaccante preme Invio. Si applicano Backspace
 *       e Ctrl-U, si scartano le sequenze di escape (frecce, tasti funzione) e la riga annullata
 *       con Ctrl-C. Il completamento con Tab avviene nell'esca: il testo completato si vede
 *       nell'output, la registrazione .cast resta la copia fedele di tutto.
 *   <li><b>output</b>: raccolto e inviato ogni {@link #FLUSH_MILLIS} ms, prima di ogni riga di
 *       input e alla chiusura, in pezzi di al massimo {@link #CHUNK} caratteri: niente viene
 *       tagliato, un output lungo diventa più eventi consecutivi.
 * </ul>
 * Ogni evento ha un numero progressivo ({@code seq}) unico nella sessione, così l'ordine tra
 * input e output si ricostruisce anche se gli eventi arrivano al collettore in blocchi.
 *
 * <p>La riga digitata dopo una richiesta di password ("Password:", "[sudo] password for…",
 * "passphrase…:") non viene mai scritta: al suo posto c'è {@link #MASK}.
 *
 * <p>{@link #CHUNK} vale 2000 perché nel file degli eventi Jackson scrive i caratteri di controllo
 * come {@code \u001b} (6 caratteri): anche un output fatto solo di sequenze ANSI resta sotto il
 * limite di 16384 caratteri per riga del collettore.
 */
final class LiveTranscript {

    static final int CHUNK = 2000;
    static final long FLUSH_MILLIS = 500;
    static final String MASK = "[nascosto]";
    /** Testo dopo l'ultimo "a capo" dell'output che fa nascondere la riga seguente. */
    private static final Pattern PASSWORD_PROMPT = Pattern.compile(
            "(?i)(password|passphrase|passwd|parola d'ordine)[^\\n]{0,80}:\\s*$");
    private static final Pattern ANSI = Pattern.compile("\u001b\\[[0-?]*[ -/]*[@-~]|\u001b[@-_]");
    private static final int TAIL = 200;

    /** Dove vanno gli eventi: stream ("input" o "output"), numero progressivo, testo. */
    interface Sink {
        void emit(String stream, long seq, String text);
    }

    private final Sink sink;
    private final StringBuilder line = new StringBuilder();
    private final StringBuilder output = new StringBuilder();
    private final StringBuilder tail = new StringBuilder();
    private final ScheduledFuture<?> ticker;
    private long seq;
    private int escape; // 0 = testo, 1 = dopo ESC, 2 = dentro "ESC [ ...", 3 = dopo "ESC O"
    private boolean secret;
    private boolean lineStarted;
    private boolean closed;

    /**
     * @param timer se non è null, invia l'output raccolto ogni {@link #FLUSH_MILLIS} ms (nei test
     *     si passa null e si chiama {@link #flushOutput()} a mano)
     */
    LiveTranscript(Sink sink, ScheduledExecutorService timer) {
        this.sink = sink;
        this.ticker = timer == null ? null
                : timer.scheduleWithFixedDelay(this::flushOutput, FLUSH_MILLIS, FLUSH_MILLIS,
                        TimeUnit.MILLISECONDS);
    }

    /** Testo già decodificato in arrivo dall'esca (stdout o stderr). */
    synchronized void output(String text) {
        if (closed || text.isEmpty()) {
            return;
        }
        output.append(text);
        tail.append(text);
        if (tail.length() > TAIL) {
            tail.delete(0, tail.length() - TAIL);
        }
        while (output.length() >= CHUNK) {
            emit("output", output.substring(0, CHUNK));
            output.delete(0, CHUNK);
        }
    }

    /** Testo già decodificato digitato dall'attaccante. */
    synchronized void input(String text) {
        if (closed) {
            return;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (escape == 1) { // "ESC [" apre una sequenza CSI, "ESC O" una SS3 (un carattere)
                escape = c == '[' ? 2 : c == 'O' ? 3 : 0;
                continue;
            }
            if (escape == 3) {
                escape = 0;
                continue;
            }
            if (escape == 2) {
                if (c >= '@' && c <= '~') {
                    escape = 0;
                }
                continue;
            }
            switch (c) {
                case '\u001b' -> escape = 1;
                case '\r', '\n' -> endLine();
                case '\u007f', '\b' -> {
                    if (!line.isEmpty()) {
                        line.setLength(line.length() - 1);
                    }
                }
                case '\u0015' -> line.setLength(0); // Ctrl-U: cancella la riga
                case '\u0003' -> resetLine();       // Ctrl-C: riga annullata
                case '\t' -> append(c);
                default -> {
                    if (c >= ' ') {
                        append(c);
                    }
                }
            }
        }
    }

    /** Invia l'output raccolto finora (chiamato dal timer, prima dell'input e alla chiusura). */
    synchronized void flushOutput() {
        if (!output.isEmpty()) {
            emit("output", output.toString());
            output.setLength(0);
        }
    }

    /** Fine sessione: invia l'output rimasto e l'eventuale riga digitata senza Invio. */
    synchronized void close() {
        if (closed) {
            return;
        }
        flushOutput();
        if (lineStarted && (secret || !line.isEmpty())) {
            emit("input", secret ? MASK : line.toString());
        }
        closed = true;
        if (ticker != null) {
            ticker.cancel(false);
        }
    }

    private void append(char c) {
        if (!lineStarted) {
            startLine();
        }
        line.append(c);
        if (!secret && line.length() >= CHUNK) { // riga lunghissima: va in più pezzi
            emit("input", line.toString());
            line.setLength(0);
        }
    }

    private void startLine() {
        lineStarted = true;
        flushOutput(); // l'output che precede il comando (prompt, output del comando prima)
        String lastLine = tail.substring(tail.lastIndexOf("\n") + 1);
        secret = PASSWORD_PROMPT.matcher(ANSI.matcher(lastLine).replaceAll("")).find();
    }

    private void endLine() {
        if (!lineStarted) {
            startLine(); // Invio su riga vuota: anche una password vuota resta nascosta
        }
        if (secret || !line.isEmpty()) {
            emit("input", secret ? MASK : line.toString());
        }
        resetLine();
        tail.setLength(0);
    }

    private void resetLine() {
        line.setLength(0);
        lineStarted = false;
        secret = false;
    }

    private void emit(String stream, String text) {
        sink.emit(stream, ++seq, text);
    }
}
