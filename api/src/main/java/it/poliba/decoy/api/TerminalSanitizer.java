package it.poliba.decoy.api;

/**
 * RS2: rimuove sequenze di escape e caratteri di controllo da un flusso terminale.
 * Mantiene lo stato tra una chiamata e l'altra, perche' una sequenza puo' essere
 * spezzata tra due eventi asciicast. Usare un'istanza per sessione e direzione.
 * L'HTML resta testo: l'escaping lo fa React.
 *
 * <p>Una stringa di controllo (OSC, DCS, ...) che non viene mai chiusa non nasconde il resto della
 * sessione: finisce al primo "a capo" o dopo {@link #MAX_STRING} caratteri.
 */
public final class TerminalSanitizer {
    private enum State { TEXT, ESC, ESC_INTER, CSI, STRING, STRING_ESC }

    /** Lunghezza massima di una stringa di controllo: oltre, si torna al testo. */
    static final int MAX_STRING = 4096;

    private State state = State.TEXT;
    private int stringLength;

    public String clean(String chunk) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < chunk.length(); i++) {
            char c = chunk.charAt(i);
            if (c == 0x18 || c == 0x1A) {          // CAN/SUB annullano la sequenza
                state = State.TEXT;
                continue;
            }
            switch (state) {
                case TEXT -> {
                    if (c == 0x1B) state = State.ESC;
                    else if (c == 0x9B) state = State.CSI;
                    else if (c == 0x90 || c == 0x98 || (c >= 0x9D && c <= 0x9F)) startString();
                    else if (c == '\n' || c == '\t' || (!Character.isISOControl(c) && !isBidi(c))) out.append(c);
                }
                case ESC -> {
                    if (c == '[') state = State.CSI;
                    else if (c == ']' || c == 'P' || c == 'X' || c == '^' || c == '_') startString();
                    else if (c >= 0x20 && c <= 0x2F) state = State.ESC_INTER;
                    else if (c != 0x1B) state = State.TEXT;
                }
                case ESC_INTER -> {
                    if (c >= 0x30) state = State.TEXT;
                }
                case CSI -> {
                    if (c >= 0x40 && c <= 0x7E) state = State.TEXT;
                    else if (c == 0x1B) state = State.ESC;
                }
                case STRING, STRING_ESC -> {
                    if (c == '\n') {                  // stringa mai chiusa: il testo riprende
                        state = State.TEXT;
                        out.append(c);
                    } else if (state == State.STRING_ESC) {
                        state = c == '\\' ? State.TEXT : State.STRING;
                    } else if (c == 0x07 || c == 0x9C) {
                        state = State.TEXT;
                    } else if (c == 0x1B) {
                        state = State.STRING_ESC;
                    } else if (++stringLength > MAX_STRING) {
                        state = State.TEXT;
                    }
                }
            }
        }
        return out.toString();
    }

    private void startString() {
        state = State.STRING;
        stringLength = 0;
    }

    /** Caratteri che invertono l'ordine di lettura del testo a schermo. */
    private static boolean isBidi(char c) {
        return (c >= 0x202A && c <= 0x202E) || (c >= 0x2066 && c <= 0x2069);
    }
}
