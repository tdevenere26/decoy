package it.poliba.decoy.orchestrator.run;

import it.poliba.decoy.orchestrator.chain.Step;
import java.util.Map;

/**
 * Esegue uno step e ne restituisce l'output come testo (su cui poi si applicano gli extract).
 *
 * <p>Riceve lo step e i valori delle variabili note finora: è l'executor a sostituire le
 * ${variabili} nei propri campi, perché ogni tipo di step ha campi diversi. Implementazioni:
 * {@link StepExecutors} (smista ai tre tipi reali) e una finta nei test di {@link ChainRunner}.
 */
public interface StepExecutor {

    /**
     * @return l'output testuale dello step, se è riuscito
     * @throws StepFailedException connessione, login o esito falliti, oppure tempo scaduto
     */
    String execute(Step step, Map<String, String> values) throws StepFailedException;
}
