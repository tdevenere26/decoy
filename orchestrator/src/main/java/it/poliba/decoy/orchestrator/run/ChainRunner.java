package it.poliba.decoy.orchestrator.run;

import it.poliba.decoy.orchestrator.chain.Chain;
import it.poliba.decoy.orchestrator.chain.Template;
import java.time.Duration;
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
 * <p>Per ogni step: 1) sostituisce le ${variabili}; 2) esegue il comando; 3) estrae i nuovi valori
 * dall'output. Al primo step che fallisce la catena si ferma: gli step dopo dipenderebbero da
 * valori che non esistono.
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
        for (Chain.Step step : chain.steps()) {
            SshCommand cmd = SshCommand.of(step.target(),
                    Template.render(step.user(), values),
                    Template.render(step.password(), values),
                    Template.render(step.command(), values),
                    Duration.ofSeconds(step.timeoutSeconds()));
            LOG.info("[{}] {}", step.id(), cmd);

            String output;
            try {
                output = executor.execute(cmd);
            } catch (StepFailedException ex) {
                throw new StepFailedException("step '" + step.id() + "': " + ex.getMessage(), ex);
            }
            values.putAll(extract(step, output));
        }
        LOG.info("catena {} completata - run_id {}", chain.scenarioId(), runId);
    }

    /** Applica le espressioni di "extract" all'output: ognuna deve trovare qualcosa. */
    private static Map<String, String> extract(Chain.Step step, String output) throws StepFailedException {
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
