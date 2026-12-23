package it.poliba.decoy.orchestrator.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.poliba.decoy.orchestrator.chain.Step;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** SSH vero (client e server MINA), senza Docker: gira in pochi secondi anche in CI. */
class SshStepExecutorTest {

    private TestSshServer server;
    private SshStepExecutor executor;

    @BeforeEach
    void start() throws Exception {
        server = new TestSshServer();
        executor = new SshStepExecutor();
    }

    @AfterEach
    void stop() throws Exception {
        executor.close();
        server.close();
    }

    /** Step SSH con valori già pronti (niente ${variabili}): l'executor li usa così come sono. */
    private Step.Ssh step(String host, int port, String password, String cmd, int timeoutSeconds) {
        return new Step.Ssh("uno", "ssh", host + ":" + port, TestSshServer.USER, password, cmd, timeoutSeconds, Map.of());
    }

    @Test
    void restituisceLOutputDelComando() throws Exception {
        String out = executor.execute(step("127.0.0.1", server.port(), TestSshServer.PASSWORD, "cat notes", 10), Map.of());

        assertEquals("TODO\n- vedi /opt/backup/backup.conf\n", out);
    }

    @Test
    void unCodiceDUscitaDiversoDaZeroEUnFallimentoConLoStderr() {
        StepFailedException ex = assertThrows(StepFailedException.class,
                () -> executor.execute(step("127.0.0.1", server.port(), TestSshServer.PASSWORD, "false", 10), Map.of()));

        assertEquals("il comando è terminato con codice 1: permesso negato", ex.getMessage());
    }

    @Test
    void unaPasswordSbagliataEUnFallimentoChiaroESenzaLaPassword() {
        StepFailedException ex = assertThrows(StepFailedException.class,
                () -> executor.execute(step("127.0.0.1", server.port(), "sbagliata", "cat notes", 10), Map.of()));

        assertTrue(ex.getMessage().startsWith("SSH non riuscito"), ex.getMessage());
        assertFalse(ex.getMessage().contains("sbagliata"), "la password non deve finire nei messaggi");
    }

    @Test
    void unComandoBloccatoSiFermaAlTimeout() {
        Instant start = Instant.now();
        StepFailedException ex = assertThrows(StepFailedException.class,
                () -> executor.execute(step("127.0.0.1", server.port(), TestSshServer.PASSWORD, "sleep", 2), Map.of()));

        assertEquals("tempo scaduto (2 s) durante il comando", ex.getMessage());
        assertTrue(Duration.between(start, Instant.now()).toSeconds() < 5, "deve fermarsi vicino ai 2 s");
    }

    @Test
    void unBersaglioSpentoEUnFallimentoNonUnBlocco() throws Exception {
        int closedPort = server.port();
        server.close(); // nessuno ascolta più su quella porta

        StepFailedException ex = assertThrows(StepFailedException.class,
                () -> executor.execute(step("127.0.0.1", closedPort, "x", "cat notes", 5), Map.of()));
        assertTrue(ex.getMessage().startsWith("SSH non riuscito"), ex.getMessage());
    }
}
