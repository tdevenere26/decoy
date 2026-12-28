package it.poliba.decoy.orchestrator.chain;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Controlli che JSON Schema non sa fare, perché legano tra loro parti diverse della catena.
 *
 * <ol>
 *   <li>ogni step punta a un bersaglio dichiarato in allowed_targets (RS9-RS11);
 *   <li>gli id degli step sono unici;
 *   <li>ogni ${variabile} è definita prima dello step che la usa (in vars o in un extract precedente);
 *   <li>nessuna variabile viene definita due volte;
 *   <li>ogni espressione di extract è valida e ha esattamente un gruppo tra parentesi;
 *   <li>gli step scambiabili sono consecutivi e nessuno usa una variabile estratta da un altro del gruppo.
 * </ol>
 *
 * <p>I campi che possono contenere ${variabile} cambiano da un tipo di step all'altro: ogni
 * {@link Step} li elenca da sé con {@link Step#variableTexts()}, così questo controllo non deve
 * sapere com'è fatto ciascun tipo.
 */
public final class ChainRules {

    private ChainRules() {}

    /** Restituisce gli errori trovati; lista vuota = catena corretta. */
    public static List<String> check(Chain chain) {
        List<String> errors = new ArrayList<>();
        Set<String> known = new HashSet<>(chain.vars().keySet());
        Set<String> stepIds = new HashSet<>();

        for (Step step : chain.steps()) {
            String where = "step '" + step.id() + "'";

            if (!chain.allowedTargets().contains(step.target())) {
                errors.add(where + ": il target " + step.target() + " non è in allowed_targets");
            }
            if (!stepIds.add(step.id())) {
                errors.add(where + ": id ripetuto");
            }
            for (String text : step.variableTexts()) {
                for (String name : Template.referencedVars(text)) {
                    if (!known.contains(name)) {
                        errors.add(where + ": usa ${" + name + "}, che non è ancora stata definita");
                    }
                }
            }
            for (Map.Entry<String, String> e : step.extract().entrySet()) {
                checkExtractPattern(where, e.getKey(), e.getValue(), errors);
                if (!known.add(e.getKey())) {
                    errors.add(where + ": la variabile " + e.getKey() + " è già definita");
                }
            }
        }
        checkInterchangeable(chain, errors);
        return errors;
    }

    private static void checkInterchangeable(Chain chain, List<String> errors) {
        List<String> ids = chain.steps().stream().map(Step::id).toList();
        Set<String> used = new HashSet<>();
        for (List<String> group : chain.interchangeableSteps()) {
            String where = "interchangeable_steps " + group;
            if (!ids.containsAll(group)) {
                errors.add(where + ": contiene uno step che non esiste");
                continue;
            }
            for (String id : group) {
                if (!used.add(id)) {
                    errors.add(where + ": lo step '" + id + "' compare due volte");
                }
            }
            int first = group.stream().mapToInt(ids::indexOf).min().orElse(0);
            int last = group.stream().mapToInt(ids::indexOf).max().orElse(0);
            if (last - first != group.size() - 1) {
                errors.add(where + ": gli step devono essere consecutivi");
                continue;
            }
            List<Step> steps = chain.steps().subList(first, last + 1);
            Set<String> extracted = new HashSet<>();
            steps.forEach(s -> extracted.addAll(s.extract().keySet()));
            for (Step step : steps) {
                for (String text : step.variableTexts()) {
                    for (String name : Template.referencedVars(text)) {
                        if (extracted.contains(name)) {
                            errors.add(where + ": lo step '" + step.id() + "' usa ${" + name
                                    + "}, estratta da uno step del gruppo");
                        }
                    }
                }
            }
        }
    }

    private static void checkExtractPattern(String where, String name, String regex, List<String> errors) {
        try {
            int groups = Pattern.compile(regex).matcher("").groupCount();
            if (groups != 1) {
                errors.add(where + ": l'espressione di " + name + " deve avere 1 gruppo tra parentesi, ne ha "
                        + groups + " (per raggruppare senza estrarre usa (?:...))");
            }
        } catch (PatternSyntaxException ex) {
            errors.add(where + ": l'espressione di " + name + " non è valida: " + ex.getDescription());
        }
    }
}
