package it.poliba.decoy.orchestrator.chain;

import java.util.List;
import java.util.Map;

/**
 * Una catena di attacco, come scritta in scenarios/*.yaml.
 *
 * <p>Solo dati: la forma è già garantita da chain.schema.json e la logica da {@link ChainRules},
 * quindi chi usa questi record non deve ricontrollare nulla. Gli step sono di tre tipi
 * (vedi {@link Step}).
 */
public record Chain(
        String scenarioId,
        String description,
        List<String> allowedTargets,
        Map<String, String> vars,
        List<Step> steps,
        Expected expected) {

    public Chain {
        vars = vars == null ? Map.of() : Map.copyOf(vars); // "vars" è facoltativo nello YAML
        allowedTargets = List.copyOf(allowedTargets);
        steps = List.copyOf(steps);
    }

    /** Allarmi attesi. Lista vuota = catena benigna. */
    public record Expected(List<ExpectedAlert> alerts) {
        public Expected {
            alerts = List.copyOf(alerts);
        }
    }

    public record ExpectedAlert(String technique, String trap) {}
}
