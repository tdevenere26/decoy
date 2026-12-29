package it.poliba.decoy.sshproxy;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Valori degli honeytoken piazzati nelle esche. Nelle registrazioni restano leggibili, perché sono la prova
 * di che cosa è stato rubato; ogni altra credenziale viene nascosta (RS17).
 */
final class Honeytokens implements Predicate<String> {

    static final Honeytokens NONE = new Honeytokens(Set.of());
    private static final Pattern NAME = Pattern.compile("HT\\d+_\\w+");

    private final Set<String> values;

    Honeytokens(Collection<String> values) {
        this.values = values.stream().filter(v -> !v.isBlank()).collect(Collectors.toUnmodifiableSet());
    }

    /** Le variabili HT01_..., HT02_... del docker-compose.yml. */
    static Honeytokens fromEnv(Map<String, String> env) {
        return new Honeytokens(env.entrySet().stream()
                .filter(e -> NAME.matcher(e.getKey()).matches()).map(Map.Entry::getValue).toList());
    }

    @Override
    public boolean test(String value) {
        return values.contains(value);
    }
}
