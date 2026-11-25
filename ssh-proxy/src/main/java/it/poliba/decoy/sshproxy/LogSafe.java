package it.poliba.decoy.sshproxy;

/** Rende sicuro per i log un testo scelto dall'attaccante (es. lo username). */
final class LogSafe {

    private LogSafe() {}

    /**
     * Sostituisce i caratteri di controllo (a capo, ESC...) con '?' e taglia a 64 caratteri.
     * Senza questo, uno username con "\n" potrebbe inserire righe finte nel log (log injection).
     */
    static String of(String s) {
        if (s == null) {
            return "null";
        }
        String cut = s.length() > 64 ? s.substring(0, 64) + "…" : s;
        StringBuilder b = new StringBuilder(cut.length());
        cut.codePoints().forEach(c -> b.appendCodePoint(Character.isISOControl(c) ? '?' : c));
        return b.toString();
    }
}
