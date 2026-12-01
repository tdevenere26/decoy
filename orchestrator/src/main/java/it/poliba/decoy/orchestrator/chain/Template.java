package it.poliba.decoy.orchestrator.chain;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * La sintassi ${nome} delle catene.
 *
 * <p>Riconosce solo nomi minuscoli (come var_name nello schema): ${HOME} o ${PATH} non sono
 * variabili della catena e arrivano intatti alla shell dell'esca.
 */
public final class Template {

    private static final Pattern VAR = Pattern.compile("\\$\\{([a-z][a-z0-9_]{0,31})}");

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
        Matcher m = VAR.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = values.get(m.group(1));
            if (value == null) {
                throw new IllegalArgumentException("variabile senza valore: ${" + m.group(1) + "}");
            }
            m.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        m.appendTail(out);
        return out.toString();
    }
}
