package it.poliba.decoy.orchestrator.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import it.poliba.decoy.orchestrator.chain.Chain;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** La logica del runner (variabili, extract, arresto) con un esecutore finto: niente rete. */
class ChainRunnerTest {

    /** Registra i comandi ricevuti e risponde con l'output preparato per ciascuno. */
    private static final class FakeExecutor implements StepExecutor {
        final List<SshCommand> received = new ArrayList<>();
        final Map<String, String> outputs;

        FakeExecutor(Map<String, String> outputs) {
            this.outputs = outputs;
        }

        @Override
        public String execute(SshCommand command) throws StepFailedException {
            received.add(command);
            String out = outputs.get(command.command());
            if (out == null) {
                throw new StepFailedException("il comando è terminato con codice 1: non trovato");
            }
            return out;
        }
    }

    private static Chain.Step step(String id, String command, Map<String, String> extract) {
        return new Chain.Step(id, "ssh", "srv-backup-01:22", "${ssh_user}", "${ssh_password}", command, 10, extract);
    }

    private static Chain chain(Chain.Step... steps) {
        return new Chain("prova", "prova", List.of("srv-backup-01:22"),
                Map.of("ssh_user", "admin", "ssh_password", "pw"), List.of(steps), new Chain.Expected(List.of()));
    }

    @Test
    void ilValoreEstrattoDaUnoStepArrivaAlSuccessivo() throws Exception {
        FakeExecutor fake = new FakeExecutor(Map.of(
                "cat ~/notes.txt", "TODO\n- ruotare (vedi /opt/backup/backup.conf)\n",
                "cat /opt/backup/backup.conf", "DB_HOST=db-prod.internal\n"));

        new ChainRunner(fake).run(chain(
                step("uno", "cat ~/notes.txt", Map.of("conf_path", "(/opt/backup/[a-z]+\\.conf)")),
                step("due", "cat ${conf_path}", Map.of("db_host", "DB_HOST=(\\S+)"))));

        assertEquals(2, fake.received.size());
        SshCommand second = fake.received.get(1);
        assertEquals("cat /opt/backup/backup.conf", second.command());
        assertEquals("admin", second.user());
        assertEquals("pw", second.password());
        assertEquals("srv-backup-01", second.host());
        assertEquals(22, second.port());
        assertEquals(Duration.ofSeconds(10), second.timeout());
    }

    @Test
    void leVariabiliDellaShellRestanoAllaShell() throws Exception {
        FakeExecutor fake = new FakeExecutor(Map.of("ls ${HOME} $PATH", ""));

        new ChainRunner(fake).run(chain(step("uno", "ls ${HOME} $PATH", Map.of())));

        assertEquals("ls ${HOME} $PATH", fake.received.get(0).command());
    }

    @Test
    void sUnExtractNonTrovaNullaLaCatenaSiFermaLi() {
        FakeExecutor fake = new FakeExecutor(Map.of("cat ~/notes.txt", "file vuoto\n"));

        StepFailedException ex = assertThrows(StepFailedException.class, () -> new ChainRunner(fake).run(chain(
                step("uno", "cat ~/notes.txt", Map.of("conf_path", "(/opt/\\S+)")),
                step("due", "cat ${conf_path}", Map.of()))));

        assertEquals("step 'uno': extract conf_path non trova «(/opt/\\S+)» nell'output", ex.getMessage());
        assertEquals(1, fake.received.size(), "lo step 'due' non deve partire");
    }

    @Test
    void ilFallimentoDiUnoStepDiceQualeStepE() {
        FakeExecutor fake = new FakeExecutor(Map.of("id", "uid=1000(admin)\n"));

        StepFailedException ex = assertThrows(StepFailedException.class, () -> new ChainRunner(fake).run(chain(
                step("uno", "id", Map.of()),
                step("due", "sudo -l", Map.of()))));

        assertEquals("step 'due': il comando è terminato con codice 1: non trovato", ex.getMessage());
    }
}
