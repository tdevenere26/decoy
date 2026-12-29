package it.poliba.decoy.sshproxy;

import java.util.regex.Pattern;

/** Riconosce dall'ultima riga dell'output se l'esca sta chiedendo una password ("[sudo] password for…:"). */
final class PasswordPrompt {

    /** Testo dopo l'ultimo "a capo" dell'output che fa nascondere la riga seguente. */
    private static final Pattern PROMPT = Pattern.compile(
            "(?i)(password|passphrase|passwd|parola d'ordine)[^\\n]{0,80}:\\s*$");
    private static final Pattern ANSI = Pattern.compile("\u001b\\[[0-?]*[ -/]*[@-~]|\u001b[@-_]");
    private static final int TAIL = 200;

    private final StringBuilder tail = new StringBuilder();

    void output(String text) {
        tail.append(text);
        if (tail.length() > TAIL) {
            tail.delete(0, tail.length() - TAIL);
        }
    }

    boolean isAsking() {
        String lastLine = tail.substring(tail.lastIndexOf("\n") + 1);
        return PROMPT.matcher(ANSI.matcher(lastLine).replaceAll("")).find();
    }

    /** L'attaccante ha risposto: la richiesta non vale per la riga dopo. */
    void answered() {
        tail.setLength(0);
    }
}
