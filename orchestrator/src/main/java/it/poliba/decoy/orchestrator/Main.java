package it.poliba.decoy.orchestrator;

import it.poliba.decoy.orchestrator.chain.Chain;
import it.poliba.decoy.orchestrator.chain.ChainLoader;
import it.poliba.decoy.orchestrator.chain.InvalidChainException;
import it.poliba.decoy.orchestrator.chain.Step;
import it.poliba.decoy.orchestrator.chain.Variant;
import it.poliba.decoy.orchestrator.compare.Collected;
import it.poliba.decoy.orchestrator.compare.Comparison;
import it.poliba.decoy.orchestrator.compare.Verdict;
import it.poliba.decoy.orchestrator.run.ChainRunner;
import it.poliba.decoy.orchestrator.run.RunReport;
import it.poliba.decoy.orchestrator.run.StepExecutors;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Riga di comando dell'orchestratore.
 *
 * <pre>
 *   validate FILE...   controlla una o più catene, senza contattare nessuno
 *   run FILE [--variant N]
 *                      controlla la catena, la esegue e scrive su stdout i dati dell'esecuzione;
 *                      con --variant esegue la variante numero N ({@link Variant}, RF29)
 *   compare FILE       confronta gli allarmi attesi dalla catena con quelli rilevati, letti da
 *                      stdin ({@link Collected}), e scrive il report su stdout ({@link Verdict})
 * </pre>
 *
 * Su stdout va solo il JSON, su una riga; i log vanno su stderr.
 *
 * <p>Codici d'uscita (li leggono chains.sh e la CI): 0 tutto bene, 1 uno step è fallito, 2 catena o
 * dati non validi, oppure comando scritto male, 3 atteso e rilevato non coincidono.
 */
public final class Main {

    static final int OK = 0;
    static final int STEP_FAILED = 1;
    static final int INVALID = 2;
    static final int MISMATCH = 3;

    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    /** Ignora i campi in più: i dati possono arricchirsi senza rompere il confronto. */
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private Main() {}

    public static void main(String[] args) {
        System.exit(execute(args));
    }

    static int execute(String[] args) {
        if (args.length >= 2 && args[0].equals("validate")) {
            return validate(Arrays.copyOfRange(args, 1, args.length));
        }
        if (args.length == 2 && args[0].equals("run")) {
            return run(Path.of(args[1]), 0);
        }
        if (args.length == 4 && args[0].equals("run") && args[2].equals("--variant")
                && args[3].matches("[1-9][0-9]{0,3}")) {
            return run(Path.of(args[1]), Integer.parseInt(args[3]));
        }
        if (args.length == 2 && args[0].equals("compare")) {
            return compare(Path.of(args[1]));
        }
        LOG.error("uso: validate FILE...  |  run FILE [--variant N]  |  compare FILE < dati.json");
        return INVALID;
    }

    private static int validate(String[] files) {
        ChainLoader loader = new ChainLoader();
        int result = OK;
        for (String file : files) {
            try {
                Chain chain = loader.load(Path.of(file));
                LOG.info("{}: valida ({}, {} step)", file, chain.scenarioId(), chain.steps().size());
            } catch (InvalidChainException ex) {
                LOG.error(ex.getMessage());
                result = INVALID; // si continua: meglio vedere tutti i file sbagliati in un colpo
            } catch (IOException ex) {
                LOG.error("{}: file non leggibile ({})", file, ex.toString());
                result = INVALID;
            }
        }
        return result;
    }

    /** @param number numero della variante, 0 = la catena com'è scritta */
    private static int run(Path file, int number) {
        Chain chain = loadOrExplain(file);
        if (chain == null) {
            return INVALID;
        }
        Variant variant = number == 0 ? Variant.none(chain) : Variant.of(chain, number);
        if (number > 0) {
            LOG.info("variante {}: ordine {}, pause {}", number,
                    variant.chain().steps().stream().map(Step::id).toList(), variant.pauses());
        }
        try (StepExecutors executors = new StepExecutors(variant.chain().client())) {
            RunReport report = new ChainRunner(executors).run(variant);
            printJson(report);
            return RunReport.DONE.equals(report.result()) ? OK : STEP_FAILED;
        }
    }

    private static int compare(Path file) {
        Chain chain = loadOrExplain(file);
        if (chain == null) {
            return INVALID;
        }
        Collected data;
        try {
            data = JSON.readValue(System.in, Collected.class);
        } catch (JacksonException ex) {
            LOG.error("dati dell'esecuzione non leggibili: {}", ex.getOriginalMessage());
            return INVALID;
        }
        // un campo dimenticato non deve diventare "nessun allarme"
        if (data == null || data.ip() == null || data.complete() == null || data.eventsFromRunner() == null
                || data.alarms() == null || data.alarms().stream().anyMatch(a -> a.events() == null)) {
            LOG.error("dati dell'esecuzione incompleti: servono ip, raccolta_completa, eventi_dal_runner e allarmi");
            return INVALID;
        }
        Verdict verdict = Comparison.of(chain, data);
        printJson(verdict);
        if (Verdict.PASSED.equals(verdict.result())) {
            LOG.info("catena {}: atteso e rilevato coincidono", chain.scenarioId());
            return OK;
        }
        LOG.error("catena {}: atteso e rilevato NON coincidono:\n  - {}", chain.scenarioId(),
                String.join("\n  - ", verdict.problems()));
        return MISMATCH;
    }

    /** Sempre UTF-8: la codifica di stdout dipende dalla lingua del sistema, e nel container è ASCII. */
    private static void printJson(Object value) {
        byte[] line = (JSON.writeValueAsString(value) + "\n").getBytes(StandardCharsets.UTF_8);
        System.out.write(line, 0, line.length);
        System.out.flush();
    }

    /** La catena, oppure null dopo aver scritto nei log perché non va bene. */
    private static Chain loadOrExplain(Path file) {
        try {
            return new ChainLoader().load(file);
        } catch (InvalidChainException ex) {
            LOG.error(ex.getMessage());
        } catch (IOException ex) {
            LOG.error("{}: file non leggibile ({})", file, ex.toString());
        }
        return null;
    }
}
