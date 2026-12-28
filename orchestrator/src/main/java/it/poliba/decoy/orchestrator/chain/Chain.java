package it.poliba.decoy.orchestrator.chain;

import java.util.List;
import java.util.Map;

/**
 * Una catena di attacco, come scritta in scenarios/*.yaml.
 *
 * <p>Solo dati: la forma è già garantita da chain.schema.json e la logica da {@link ChainRules},
 * quindi chi usa questi record non deve ricontrollare nulla. Gli step sono di tre tipi
 * (vedi {@link Step}).
 *
 * @param client come si presenta l'attaccante (RF21); null = i valori delle librerie
 * @param interchangeableSteps gruppi di step consecutivi che si possono eseguire in un altro ordine:
 *     servono alle varianti della catena (RF29, vedi {@link Variant})
 */
public record Chain(
        String scenarioId,
        String description,
        List<String> allowedTargets,
        Map<String, String> vars,
        Client client,
        List<List<String>> interchangeableSteps,
        List<Step> steps,
        Expected expected) {

    public Chain {
        vars = Step.ordered(vars); // "vars" è facoltativo nello YAML
        allowedTargets = List.copyOf(allowedTargets);
        steps = List.copyOf(steps);
        interchangeableSteps = interchangeableSteps == null ? List.of()
                : interchangeableSteps.stream().map(List::copyOf).toList();
    }

    /** Senza identità del client né step scambiabili. */
    public Chain(String scenarioId, String description, List<String> allowedTargets, Map<String, String> vars,
            List<Step> steps, Expected expected) {
        this(scenarioId, description, allowedTargets, vars, null, null, steps, expected);
    }

    /**
     * @param userAgent intestazione User-Agent degli step HTTP
     * @param sshBanner versione annunciata dal client SSH, senza il prefisso "SSH-2.0-"
     */
    public record Client(String userAgent, String sshBanner) {}

    /** Allarmi attesi. Lista vuota = catena benigna. */
    public record Expected(List<ExpectedAlert> alerts) {
        public Expected {
            alerts = List.copyOf(alerts);
        }
    }

    public record ExpectedAlert(String technique, String trap) {}
}
