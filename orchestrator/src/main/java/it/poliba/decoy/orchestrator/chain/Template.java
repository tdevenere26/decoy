package it.poliba.decoy.orchestrator.chain;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * La sintassi ${nome} delle catene.
 *
 * <p>Riconosce solo nomi minuscoli (come var_name nello schema): ${HOME} o ${PATH} non sono
 * variabili della catena e arrivano intatti alla shell dell'esca.
 */
public final class Template {

    private static final Pattern VAR = Pattern.compile("\\$\\{([a-z][a-z0-9_]{0,31})}");

    private static final int MIN_MASKED_LENGTH = 3;

    private Template() {}

    /** Nomi delle variabili usate nel testo, nell'ordine in cui compaiono. */
    public static Set<String> referencedVars(String text) {
        Set<String> names = new LinkedHashSet<>();
        Matcher m = VAR.matcher(text);
        while (m.find()) {
            names.add(m.group(1));
        }
        return names;
    }

    /**
     * Sostituisce ogni ${nome} con il suo valore.
     *
     * @throws IllegalArgumentException se una variabile non ha valore. Con una catena già
     *     controllata da ChainRules non succede: è una rete di sicurezza, non un caso previsto.
     */
    public static String render(String text, Map<String, String> values) {
        return render(text, values, UnaryOperator.identity());
    }

    /** Come {@link #render(String, Map)}, ma ogni valore passa prima da {@code encode}. */
    public static String render(String text, Map<String, String> values, UnaryOperator<String> encode) {
        Matcher m = VAR.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = values.get(m.group(1));
            if (value == null) {
                throw new IllegalArgumentException("variabile senza valore: ${" + m.group(1) + "}");
            }
            m.appendReplacement(out, Matcher.quoteReplacement(encode.apply(value)));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Codifica per un segmento del percorso di un URL: lo spazio è %20 e "/" diventa %2F. */
    public static String encodePathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /**
     * L'inverso di {@code render}, per i messaggi che arrivano da fuori (errori del server, delle
     * librerie): al posto di ogni valore, anche codificato per l'URL, torna il suo ${nome}. Tra i
     * valori ci sono password trovate dalla catena, che non devono finire nei log né nei report.
     *
     * <p>I valori di uno o due caratteri restano: non proteggono nulla e, sostituendoli,
     * "SQLSTATE 28P01" diventerebbe illeggibile.
     */
    public static String mask(String text, Map<String, String> values) {
        Map<String, String> nameOf = new HashMap<>();
        values.forEach((name, value) -> {
            if (value.length() >= MIN_MASKED_LENGTH) {
                for (String form : List.of(value, URLEncoder.encode(value, StandardCharsets.UTF_8),
                        encodePathSegment(value))) {
                    nameOf.putIfAbsent(form, name);
                }
            }
        });
        if (nameOf.isEmpty()) {
            return text;
        }
        // in un solo passaggio e dal più lungo: di un valore che ne contiene un altro non resta un pezzo
        String anyValue = nameOf.keySet().stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .map(Pattern::quote).collect(Collectors.joining("|"));
        return Pattern.compile(anyValue).matcher(text)
                .replaceAll(m -> Matcher.quoteReplacement("${" + nameOf.get(m.group()) + "}"));
    }
}
