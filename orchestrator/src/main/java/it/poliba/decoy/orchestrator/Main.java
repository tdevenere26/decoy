package it.poliba.decoy.orchestrator;

import it.poliba.decoy.orchestrator.chain.Chain;
import it.poliba.decoy.orchestrator.chain.ChainLoader;
import it.poliba.decoy.orchestrator.chain.InvalidChainException;
import it.poliba.decoy.orchestrator.run.ChainRunner;
import it.poliba.decoy.orchestrator.run.SshStepExecutor;
import it.poliba.decoy.orchestrator.run.StepFailedException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Riga di comando dell'orchestratore.
 *
 * <pre>
 *   validate FILE...   controlla una o più catene, senza contattare nessuno
 *   run FILE           controlla la catena e la esegue
 * </pre>
 *
 * Codici d'uscita (li legge la CI): 0 tutto bene, 1 uno step è fallito, 2 catena non valida o
 * comando scritto male.
 */
public final class Main {

    static final int OK = 0;
    static final int STEP_FAILED = 1;
    static final int INVALID = 2;

    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    private Main() {}

    public static void main(String[] args) {
        System.exit(execute(args));
    }

    static int execute(String[] args) {
        if (args.length >= 2 && args[0].equals("validate")) {
            return validate(Arrays.copyOfRange(args, 1, args.length));
        }
        if (args.length == 2 && args[0].equals("run")) {
            return run(Path.of(args[1]));
        }
        LOG.error("uso: validate FILE...  |  run FILE");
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

    private static int run(Path file) {
        Chain chain;
        try {
            chain = new ChainLoader().load(file);
        } catch (InvalidChainException ex) {
            LOG.error(ex.getMessage());
            return INVALID;
        } catch (IOException ex) {
            LOG.error("{}: file non leggibile ({})", file, ex.toString());
            return INVALID;
        }
        try (SshStepExecutor ssh = new SshStepExecutor()) {
            new ChainRunner(ssh).run(chain);
            return OK;
        } catch (StepFailedException ex) {
            LOG.error("catena {} interrotta: {}", chain.scenarioId(), ex.getMessage());
            return STEP_FAILED;
        } catch (IOException ex) {
            LOG.warn("chiusura del client SSH: {}", ex.toString()); // la catena era già finita bene
            return OK;
        }
    }
}
