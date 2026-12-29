package it.poliba.decoy.common;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Trova le credenziali scritte in un comando o in una risposta, per nasconderle prima di salvarle (RS17).
 *
 * <p>Riconosce le forme in cui una password compare di solito: una variabile o una riga di configurazione
 * ({@code PGPASSWORD=...}, {@code "password": "..."}), un'opzione ({@code --password=...}, {@code sshpass -p
 * ...}, {@code -u utente:...}), un indirizzo ({@code https://utente:...@server}) e il testo passato a {@code
 * sudo -S}, {@code chpasswd} o {@code passwd}. Una password in un'altra forma, per esempio come argomento
 * qualsiasi, non si distingue dal resto.
 *
 * <p>In un terminale il testo arriva con le correzioni di chi scrive: Backspace, Ctrl-U, colori, a capo alla
 * fine dello schermo. La ricerca avviene sul testo come si legge sullo schermo, ma si nascondono i caratteri
 * originali, compresi quelli cancellati in mezzo alla password.
 */
public final class CredentialText {

    public static final String MASK = "[nascosto]";

    /**
     * I gruppi v, u e w sono il valore da nascondere, senza le virgolette. Le ripetizioni hanno un tetto: il
     * testo lo sceglie l'attaccante, e senza limite una riga lunga costerebbe un tempo quadratico.
     */
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(?:\\b\\w{0,40}(?:passw(?:or)?d|passwd|pwd|secret|token|api_?key)\\w{0,40}['\"]?(?:=| = | ?: ?)"
            + "|--(?:password|passwd|pass|token)[= ] {0,8}|\\bsshpass {1,8}-p {0,8}"
            + "|\\bcurl\\b[^|;&]{0,200}? -u {0,8}['\"]?[^\\s:'\"]{1,64}:"
            + "|\\bmysql(?:dump)?\\b[^|;&]{0,200}? -p(?=\\S))(?<q>['\"]?)(?<v>[^\\s'\"]+)"
            + "|://[^\\s:/@]{1,64}:(?<u>[^\\s@/]+)@"
            + "|\\becho {1,8}(?:-\\w{1,4} {1,8})?['\"]?(?<w>[^\\s'\"|]+)['\"]? {0,8}\\|"
            + " {0,8}(?:sudo {1,8}(?:-\\w{1,8} {1,8}){0,4}?-\\w{0,8}S\\b|(?:sudo {1,8})?(?:chpasswd|passwd)\\b)");

    /** Intervallo di caratteri da nascondere: da start compreso a end escluso. */
    public record Range(int start, int end) {}

    private CredentialText() {}

    /** Il testo con {@link #MASK} al posto di ogni credenziale, tranne quelle che keep accetta (honeytoken). */
    public static String hide(String text, Predicate<String> keep) {
        List<Range> ranges = find(text, keep);
        if (ranges.isEmpty()) {
            return text;
        }
        StringBuilder out = new StringBuilder();
        int from = 0;
        for (Range r : ranges) {
            out.append(text, from, r.start()).append(MASK);
            from = r.end();
        }
        return out.append(text, from, text.length()).toString();
    }

    /** Le credenziali presenti nel testo, in ordine e senza sovrapposizioni. */
    public static List<Range> find(CharSequence text, Predicate<String> keep) {
        Screen screen = new Screen(text);
        List<Range> found = new ArrayList<>();
        Matcher m = SECRET.matcher(screen.text);
        while (m.find()) {
            String group = m.group("v") != null ? "v" : m.group("u") != null ? "u" : "w";
            String value = m.group(group);
            // una variabile ("$PASS") non è una credenziale: è il suo nome
            if (!value.startsWith("$") && !keep.test(value)) {
                found.add(new Range(screen.rawIndex(m.start(group)), screen.rawIndex(m.end(group))));
            }
        }
        return found;
    }

    /** Il testo come appare sullo schermo, con la posizione di ogni carattere nel testo originale. */
    private static final class Screen {

        final StringBuilder text = new StringBuilder();
        private final int[] raw;
        private final int rawLength;

        Screen(CharSequence s) {
            raw = new int[s.length()];
            rawLength = s.length();
            int i = 0;
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == '\u001b') {
                    i = afterEscape(s, i);
                } else if (c == '\b' || c == '\u007f') {
                    if (!text.isEmpty() && text.charAt(text.length() - 1) != '\n') {
                        text.setLength(text.length() - 1);
                    }
                    i++;
                } else if (c == '\u0015') { // Ctrl-U: cancella la riga
                    text.setLength(Math.max(text.lastIndexOf("\n"), text.lastIndexOf("\r")) + 1);
                    i++;
                } else if (c == ' ' && i + 1 < s.length() && s.charAt(i + 1) == '\r'
                        && (i + 2 >= s.length() || s.charAt(i + 2) != '\n')) {
                    i += 2; // la shell va a capo da sola alla fine dello schermo: la parola continua
                } else {
                    raw[text.length()] = i;
                    text.append(c);
                    i++;
                }
            }
        }

        int rawIndex(int screenIndex) {
            return screenIndex < text.length() ? raw[screenIndex] : rawLength;
        }

        private static int afterEscape(CharSequence s, int i) {
            if (i + 1 >= s.length()) {
                return s.length();
            }
            char kind = s.charAt(i + 1);
            if (kind != '[') {
                return Math.min(s.length(), i + (kind == 'O' ? 3 : 2));
            }
            int j = i + 2;
            while (j < s.length() && s.charAt(j) >= ' ' && s.charAt(j) < '@') {
                j++;
            }
            return Math.min(s.length(), j + 1);
        }
    }
}
