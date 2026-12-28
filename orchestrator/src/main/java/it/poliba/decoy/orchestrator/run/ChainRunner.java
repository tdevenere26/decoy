package it.poliba.decoy.orchestrator.run;

import it.poliba.decoy.orchestrator.chain.Chain;
import it.poliba.decoy.orchestrator.chain.Step;
import it.poliba.decoy.orchestrator.chain.Template;
import it.poliba.decoy.orchestrator.chain.Variant;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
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

    private static final SecureRandom RANDOM = new SecureRandom();

    private final StepExecutor executor;

    public ChainRunner(StepExecutor executor) {
        this.executor = executor;
    }

    /**
     * Esegue la catena e racconta com'è andata; non lancia eccezioni per uno step che fallisce,
     * nemmeno per un errore non previsto. Il run_id compare nella prima e nell'ultima riga dei log e
     * nel report: serve a ritrovare l'esecuzione.
     */
    public RunReport run(Chain chain) {
        return run(Variant.none(chain));
    }

    /** Come {@link #run(Chain)}, con le pause della variante prima di ogni step. */
    public RunReport run(Variant variant) {
        Chain chain = variant.chain();
        String runId = newRunId();
        LOG.info("catena {} - run_id {} - {} step", chain.scenarioId(), runId, chain.steps().size());

        String start = Instant.now().toString();
        Map<String, String> values = new HashMap<>(chain.vars());
        List<RunReport.StepResult> results = new ArrayList<>();
        String error = null;
        for (Step step : chain.steps()) {
            if (error != null) {
                results.add(new RunReport.StepResult(
                        step.id(), step.type(), step.target(), null, null, RunReport.NOT_RUN, null));
                continue;
            }
            pause(variant.pauses().get(results.size()));
            String stepStart = Instant.now().toString();
            String stepError = attempt(step, values);
            results.add(new RunReport.StepResult(step.id(), step.type(), step.target(), stepStart,
                    Instant.now().toString(), stepError == null ? RunReport.DONE : RunReport.FAILED, stepError));
            if (stepError != null) {
                error = "step '" + step.id() + "': " + stepError;
            }
        }
        if (error == null) {
            LOG.info("catena {} completata - run_id {}", chain.scenarioId(), runId);
        } else {
            LOG.error("catena {} interrotta - run_id {}: {}", chain.scenarioId(), runId, error);
        }
        return new RunReport(chain.scenarioId(), runId, start, Instant.now().toString(),
                error == null ? RunReport.DONE : RunReport.FAILED, error, results,
                chain.client() == null ? null
                        : new RunReport.ClientIdentity(chain.client().userAgent(), chain.client().sshBanner()));
    }

    private static void pause(Duration duration) {
        if (duration.isZero()) {
            return;
        }
        try {
            Thread.sleep(duration);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt(); // lo step successivo fallirà subito: chi ci ferma vuole uscire
        }
    }

    /** 80 bit casuali in 20 cifre esadecimali: la colonna chain_run_id del database è varchar(20). */
    private static String newRunId() {
        byte[] id = new byte[10];
        RANDOM.nextBytes(id);
        return HexFormat.of().formatHex(id);
    }

    /**
     * Uno step: esecuzione, poi estrazione dei valori, che si aggiungono a {@code values}.
     *
     * @return null se è riuscito, altrimenti il motivo, con ${nome} al posto dei valori
     */
    private String attempt(Step step, Map<String, String> values) {
        try {
            values.putAll(extract(step, executor.execute(step, values)));
            return null;
        } catch (StepFailedException ex) {
            return Template.mask(ex.getMessage(), values);
        } catch (RuntimeException ex) {
            // una libreria che lancia un'eccezione non prevista non deve far cadere il runner senza report
            return Template.mask("errore imprevisto (" + ex.getClass().getSimpleName() + "): " + ex.getMessage(),
                    values);
        }
    }

    /** Applica le espressioni di "extract" all'output: ognuna deve trovare qualcosa. */
    private static Map<String, String> extract(Step step, String output) throws StepFailedException {
        Map<String, String> found = new HashMap<>();
        for (Map.Entry<String, String> e : step.extract().entrySet()) {
            String value = find(e.getKey(), e.getValue(), output);
            found.put(e.getKey(), value);
            // mai il valore: spesso è una password
            LOG.info("[{}] estratto {} ({} caratteri)", step.id(), e.getKey(), value.length());
        }
        return found;
    }

    private static String find(String name, String regex, String output) throws StepFailedException {
        try {
            Matcher m = Pattern.compile(regex).matcher(output);
            if (m.find() && m.group(1) != null) {
                return m.group(1);
            }
        } catch (StackOverflowError ex) {
            // succede con alternative ripetute, come (?:a|b)*, su un output lungo
            throw new StepFailedException("extract " + name + ": espressione troppo pesante per questo output", ex);
        }
        throw new StepFailedException("extract " + name + " non trova «" + regex + "» nell'output");
    }
}
