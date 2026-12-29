package it.poliba.decoy.sshproxy;

import it.poliba.decoy.common.CredentialText;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Trascrizione dal vivo di una sessione SSH (RF31): ogni comando digitato e l'output dell'esca
 * diventano eventi mentre la sessione è ancora aperta, non solo alla fine.
 *
 * <ul>
 *   <li><b>input</b>: una riga per evento, quando l'attaccante preme Invio. Si applicano Backspace
 *       e Ctrl-U, si scartano le sequenze di escape (frecce, tasti funzione) e la riga annullata
 *       con Ctrl-C. Il completamento con Tab avviene nell'esca: il testo completato si vede
 *       nell'output, la registrazione .cast contiene tutti i tasti.
 *   <li><b>output</b>: le righe finite partono ogni {@link #FLUSH_MILLIS} ms; quella ancora aperta
 *       (di solito il prompt, o l'eco di ciò che si sta digitando) prima della riga di input successiva
 *       e alla chiusura. Pezzi di al massimo {@link #CHUNK} caratteri: niente viene tagliato.
 * </ul>
 * Ogni evento ha un numero progressivo ({@code seq}) unico nella sessione, così l'ordine tra
 * input e output si ricostruisce anche se gli eventi arrivano al collettore in blocchi.
 *
 * <p>La riga digitata dopo una richiesta di password ("Password:", "[sudo] password for…",
 * "passphrase…:") non viene mai scritta: al suo posto c'è {@link #MASK}. Lo stesso vale per le
 * credenziali dentro un comando o una risposta ({@link CredentialText}), tranne gli honeytoken (RS17).
 *
 * <p>{@link #CHUNK} vale 2000 perché nel file degli eventi Jackson scrive i caratteri di controllo
 * come {@code \u001b} (6 caratteri): anche un output fatto solo di sequenze ANSI resta sotto il
 * limite di 16384 caratteri per riga del collettore.
 */
final class LiveTranscript {

    static final int CHUNK = 2000;
    static final long FLUSH_MILLIS = 500;
    static final String MASK = CredentialText.MASK;
    private static final Pattern VALUE_REST = Pattern.compile("^[^\\s'\"]+");

    /** Dove vanno gli eventi: stream ("input" o "output"), numero progressivo, testo. */
    interface Sink {
        void emit(String stream, long seq, String text);
    }

    private final Sink sink;
    private final StringBuilder line = new StringBuilder();
    private final StringBuilder output = new StringBuilder();
    private final PasswordPrompt prompt = new PasswordPrompt();
    private final Predicate<String> honeytoken;
    private final ScheduledFuture<?> ticker;
    private long seq;
    private int escape; // 0 = testo, 1 = dopo ESC, 2 = dentro "ESC [ ...", 3 = dopo "ESC O"
    private boolean secret;
    private boolean lineStarted;
    private boolean closed;
    private boolean secretCut; // l'ultimo output inviato finiva dentro una credenziale

    /**
     * @param timer se non è null, invia l'output raccolto ogni {@link #FLUSH_MILLIS} ms (nei test
     *     si passa null)
     * @param honeytoken valori che restano leggibili
     */
    LiveTranscript(Sink sink, ScheduledExecutorService timer, Predicate<String> honeytoken) {
        this.sink = sink;
        this.honeytoken = honeytoken;
        this.ticker = timer == null ? null
                : timer.scheduleWithFixedDelay(this::flushLines, FLUSH_MILLIS, FLUSH_MILLIS,
                        TimeUnit.MILLISECONDS);
    }

    /** Testo già decodificato in arrivo dall'esca (stdout o stderr). */
    synchronized void output(String text) {
        if (closed || text.isEmpty()) {
            return;
        }
        output.append(text);
        prompt.output(text);
        while (output.length() >= CHUNK) {
            emitOutput(CHUNK);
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

    /** Invia le righe di output finite. Quella aperta aspetta: potrebbe contenere mezza password. */
    private synchronized void flushLines() {
        emitOutput(output.lastIndexOf("\n") + 1);
    }

    private void emitOutput(int length) {
        if (length == 0) {
            return;
        }
        String text = output.substring(0, length);
        output.delete(0, length);
        if (secretCut) { // la password era a cavallo di due pezzi: la maschera c'è già
            text = VALUE_REST.matcher(text).replaceFirst("");
        }
        List<CredentialText.Range> found = CredentialText.find(text, honeytoken);
        secretCut = !found.isEmpty() && found.getLast().end() == text.length();
        if (!text.isEmpty()) {
            emit("output", CredentialText.hide(text, honeytoken));
        }
    }

    /** Fine sessione: invia l'output rimasto e l'eventuale riga digitata senza Invio. */
    synchronized void close() {
        if (closed) {
            return;
        }
        emitOutput(output.length());
        if (lineStarted && (secret || !line.isEmpty())) {
            emit("input", typed());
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
            emit("input", typed());
            line.setLength(0);
        }
    }

    private void startLine() {
        lineStarted = true;
        emitOutput(output.length()); // ciò che precede il comando (prompt, output del comando prima)
        secret = prompt.isAsking();
    }

    private void endLine() {
        if (!lineStarted) {
            startLine(); // Invio su riga vuota: anche una password vuota resta nascosta
        }
        if (secret || !line.isEmpty()) {
            emit("input", typed());
        }
        resetLine();
        prompt.answered();
    }

    private String typed() {
        return secret ? MASK : CredentialText.hide(line.toString(), honeytoken);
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
