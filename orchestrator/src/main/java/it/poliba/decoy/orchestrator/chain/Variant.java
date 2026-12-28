package it.poliba.decoy.orchestrator.chain;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Una variante di una catena (RF29): stesso attacco e stessi allarmi attesi, ma con step in un altro
 * ordine, pause diverse e un client diverso. Se il rilevamento funziona anche così, le regole non sono
 * costruite sul singolo test. L'indirizzo di origine lo cambia chains.sh, che dà un IP a ogni esecuzione.
 *
 * <p>Lo stesso numero dà sempre la stessa variante: una prova fallita si può ripetere.
 *
 * @param pauses attesa prima di ogni step (la prima è zero), tante quanti gli step
 */
public record Variant(Chain chain, List<Duration> pauses) {

    private static final List<Chain.Client> CLIENTS = List.of(
            new Chain.Client("curl/8.5.0", "OpenSSH_9.6p1 Ubuntu-3ubuntu13.5"),
            new Chain.Client("python-requests/2.32.3", "paramiko_3.4.0"),
            new Chain.Client("Mozilla/5.0 (X11; Linux x86_64; rv:128.0) Gecko/20100101 Firefox/128.0", "libssh2_1.11.0"));
    private static final int MIN_PAUSE_MS = 300;
    private static final int MAX_PAUSE_MS = 3000;

    /** La catena com'è scritta, senza pause. */
    public static Variant none(Chain chain) {
        return new Variant(chain, Collections.nCopies(chain.steps().size(), Duration.ZERO));
    }

    /** @param number da 1 in su */
    public static Variant of(Chain chain, int number) {
        List<Step> steps = new ArrayList<>(chain.steps());
        for (List<String> group : chain.interchangeableSteps()) {
            int from = indexOf(steps, group);
            // una rotazione, non un ordine casuale: la variante 1 cambia sempre qualcosa
            Collections.rotate(steps.subList(from, from + group.size()), number);
        }
        Random random = new Random(number);
        List<Duration> pauses = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            pauses.add(i == 0 ? Duration.ZERO
                    : Duration.ofMillis(random.nextInt(MIN_PAUSE_MS, MAX_PAUSE_MS + 1)));
        }
        Chain changed = new Chain(chain.scenarioId(), chain.description(), chain.allowedTargets(), chain.vars(),
                CLIENTS.get((number - 1) % CLIENTS.size()), chain.interchangeableSteps(), steps, chain.expected());
        return new Variant(changed, List.copyOf(pauses));
    }

    /** Posizione del primo step del gruppo: che siano consecutivi lo garantisce {@link ChainRules}. */
    private static int indexOf(List<Step> steps, List<String> group) {
        for (int i = 0; i < steps.size(); i++) {
            if (group.contains(steps.get(i).id())) {
                return i;
            }
        }
        throw new IllegalArgumentException("step non trovati: " + group);
    }
}
