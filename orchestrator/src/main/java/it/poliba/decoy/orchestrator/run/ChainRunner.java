package it.poliba.decoy.orchestrator.run;

import it.poliba.decoy.orchestrator.chain.Chain;
import it.poliba.decoy.orchestrator.chain.Step;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Esegue una catena già controllata: uno step dopo l'altro, senza intervento manuale.
 *
 * <p>Per ogni step: 1) l'executor sostituisce le ${variabili} nei propri campi ed esegue; 2) si
 * estraggono i nuovi valori dall'output. Al primo step che fallisce la catena si ferma: gli step
 * dopo dipenderebbero da valori che non esistono. Il runner non sa che tipo sia lo step: lo smista
 * {@link StepExecutors}.
 */
public final class ChainRunner {

    private static final Logger LOG = LoggerFactory.getLogger(ChainRunner.class);

    private final StepExecutor executor;

    public ChainRunner(StepExecutor executor) {
        this.executor = executor;
    }

    /** Il run_id compare in ogni riga di inizio e fine: serve a ritrovare l'esecuzione nei log. */
    public void run(Chain chain) throws StepFailedException {
        String runId = UUID.randomUUID().toString();
        LOG.info("catena {} - run_id {} - {} step", chain.scenarioId(), runId, chain.steps().size());

        Map<String, String> values = new HashMap<>(chain.vars());
        for (Step step : chain.steps()) {
            String output;
            try {
                output = executor.execute(step, values);
            } catch (StepFailedException ex) {
                throw new StepFailedException("step '" + step.id() + "': " + ex.getMessage(), ex);
            }
            values.putAll(extract(step, output));
        }
        LOG.info("catena {} completata - run_id {}", chain.scenarioId(), runId);
    }

    /** Applica le espressioni di "extract" all'output: ognuna deve trovare qualcosa. */
    private static Map<String, String> extract(Step step, String output) throws StepFailedException {
        Map<String, String> found = new HashMap<>();
        for (Map.Entry<String, String> e : step.extract().entrySet()) {
            Matcher m = Pattern.compile(e.getValue()).matcher(output);
            if (!m.find()) {
                throw new StepFailedException("step '" + step.id() + "': extract " + e.getKey()
                        + " non trova «" + e.getValue() + "» nell'output");
            }
            found.put(e.getKey(), m.group(1));
            LOG.info("[{}] estratto {} = {}", step.id(), e.getKey(), m.group(1));
        }
        return found;
    }
}
