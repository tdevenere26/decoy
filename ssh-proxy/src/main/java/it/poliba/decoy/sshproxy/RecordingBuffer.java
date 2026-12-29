package it.poliba.decoy.sshproxy;

import it.poliba.decoy.common.CredentialText;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Deque;
import java.util.List;
import java.util.function.Predicate;

/**
 * Trattiene in memoria la riga non ancora finita di una sessione, così una password digitata un tasto alla
 * volta si riconosce intera e viene nascosta PRIMA di arrivare sul disco (RS17).
 *
 * <p>Input, output ed errori sono tre flussi separati. Un evento esce quando la sua riga è finita e sono
 * usciti quelli prima di lui: ordine e istanti restano quelli veri. Una riga senza fine esce comunque oltre
 * {@link #MAX_PENDING} caratteri. Se il proxy viene ucciso si perde al massimo la riga in corso.
 */
final class RecordingBuffer {

    static final int MAX_PENDING = 64 * 1024;

    /** Riceve gli eventi da scrivere. */
    interface Sink {
        void write(double seconds, String type, String data) throws IOException;
    }

    /** Un pezzo di flusso; in hidden i caratteri da nascondere. */
    private static final class Frame {
        final double seconds;
        final Channel channel; // null = evento senza testo da controllare (ridimensionamento)
        final String type;
        String text;
        BitSet hidden = new BitSet();
        int complete; // quanti caratteri, dall'inizio, appartengono a righe già finite

        Frame(double seconds, Channel channel, String type, String text) {
            this.seconds = seconds;
            this.channel = channel;
            this.type = type;
            this.text = text;
        }
    }

    /** Stato di un flusso: maskOpen dice se l'ultimo carattere scritto era già dentro una password. */
    static final class Channel {
        private final boolean input;
        private boolean maskOpen;

        private Channel(boolean input) {
            this.input = input;
        }

        private boolean endsLine(char c) {
            return c == '\n' || input && c == '\r';
        }
    }

    final Channel input = new Channel(true);
    final Channel output = new Channel(false);
    final Channel error = new Channel(false);

    private final Sink sink;
    private final Predicate<String> honeytoken;
    private final Deque<Frame> pending = new ArrayDeque<>();
    private int pendingChars;

    RecordingBuffer(Sink sink, Predicate<String> honeytoken) {
        this.sink = sink;
        this.honeytoken = honeytoken;
    }

    /** @param secret caratteri di text digitati dopo una richiesta di password, da nascondere comunque */
    void add(double seconds, Channel channel, String type, String text, BitSet secret) throws IOException {
        Frame f = new Frame(seconds, channel, type, text);
        f.hidden.or(secret);
        pending.add(f);
        pendingChars += text.length();
        boolean full = pendingChars > MAX_PENDING;
        if (full || text.chars().anyMatch(c -> channel.endsLine((char) c))) {
            settle(channel, false);
        }
        if (full) {
            flush();
        } else {
            writeReady();
        }
    }

    void add(double seconds, String type, String data) throws IOException {
        pending.add(new Frame(seconds, null, type, data));
        writeReady();
    }

    /** Fine della sessione, o troppo testo in attesa: esce tutto, comprese le righe non finite. */
    void flush() throws IOException {
        for (Channel c : new Channel[] {input, output, error}) {
            settle(c, true);
        }
        writeReady();
    }

    /** Cerca le credenziali nelle righe finite di un flusso e segna i caratteri da nascondere. */
    private void settle(Channel channel, boolean all) {
        List<Frame> frames = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        for (Frame f : pending) {
            if (f.channel == channel) {
                frames.add(f);
                text.append(f.text);
            }
        }
        int cut = text.length();
        while (!all && cut > 0 && !channel.endsLine(text.charAt(cut - 1))) {
            cut--;
        }
        List<CredentialText.Range> found = CredentialText.find(text.substring(0, cut), honeytoken);
        int start = 0;
        for (Frame f : frames) {
            int end = start + f.text.length();
            f.complete = Math.clamp(cut - start, 0, f.text.length());
            for (CredentialText.Range r : found) {
                if (r.start() < end && r.end() > start) {
                    f.hidden.set(Math.max(r.start(), start) - start, Math.min(r.end(), end) - start);
                }
            }
            start = end;
        }
    }

    private void writeReady() throws IOException {
        while (!pending.isEmpty()) {
            Frame f = pending.peek();
            if (f.channel == null) {
                sink.write(f.seconds, f.type, f.text);
                pending.remove();
                continue;
            }
            if (f.complete == 0 && !f.text.isEmpty()) {
                return;
            }
            write(f, f.complete);
            pendingChars -= f.complete;
            if (f.complete < f.text.length()) { // il resto del pezzo è la riga ancora aperta
                f.hidden = f.hidden.get(f.complete, f.text.length());
                f.text = f.text.substring(f.complete);
                f.complete = 0;
                return;
            }
            pending.remove();
        }
    }

    /** Al primo carattere nascosto scrive la maschera, agli altri niente. */
    private void write(Frame f, int length) throws IOException {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < length; i++) {
            boolean hide = f.hidden.get(i);
            if (!hide) {
                out.append(f.text.charAt(i));
            } else if (!f.channel.maskOpen) {
                out.append(CredentialText.MASK);
            }
            f.channel.maskOpen = hide;
        }
        if (!out.isEmpty()) {
            sink.write(f.seconds, f.type, out.toString());
        }
    }
}
