package it.poliba.decoy.orchestrator.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.poliba.decoy.orchestrator.chain.Chain;
import it.poliba.decoy.orchestrator.chain.Step;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * La logica del runner (passaggio dei valori, extract, arresto) con un esecutore finto: niente rete.
 * Il runner non sa che tipo sia lo step e non sostituisce le ${variabili} (lo fanno gli executor):
 * qui basta un {@link Step.Ssh} come portatore di id ed extract.
 */
class ChainRunnerTest {

    /** Registra ogni step ricevuto e i valori noti in quel momento; risponde con l'output preparato per id. */
    private static final class FakeExecutor implements StepExecutor {
        final List<Step> steps = new ArrayList<>();
        final List<Map<String, String>> valuesSeen = new ArrayList<>();
        final Map<String, String> outputByStepId;

        FakeExecutor(Map<String, String> outputByStepId) {
            this.outputByStepId = outputByStepId;
        }

        @Override
        public String execute(Step step, Map<String, String> values) throws StepFailedException {
            steps.add(step);
            valuesSeen.add(Map.copyOf(values));
            String out = outputByStepId.get(step.id());
            if (out == null) {
                throw new StepFailedException("il comando è terminato con codice 1: non trovato");
            }
            return out;
        }
    }

    private static Step step(String id, Map<String, String> extract) {
        return new Step.Ssh(id, "ssh", "srv-backup-01:22", "${ssh_user}", "${ssh_password}", "cmd", 10, extract);
    }

    private static Chain chain(Step... steps) {
        return new Chain("prova", "prova", List.of("srv-backup-01:22"),
                Map.of("ssh_user", "admin", "ssh_password", "pw"), List.of(steps), new Chain.Expected(List.of()));
    }

    @Test
    void ilValoreEstrattoDaUnoStepArrivaAlSuccessivo() throws Exception {
        FakeExecutor fake = new FakeExecutor(Map.of(
                "uno", "TODO\n- ruotare (vedi /opt/backup/backup.conf)\n",
                "due", "DB_HOST=db-prod.internal\n"));

        new ChainRunner(fake).run(chain(
                step("uno", Map.of("conf_path", "(/opt/backup/[a-z]+\\.conf)")),
                step("due", Map.of("db_host", "DB_HOST=(\\S+)"))));

        assertEquals(2, fake.steps.size());
        // allo step "due" il runner passa i valori di partenza più quello estratto dallo step "uno"
        Map<String, String> alloStepDue = fake.valuesSeen.get(1);
        assertEquals("/opt/backup/backup.conf", alloStepDue.get("conf_path"));
        assertEquals("admin", alloStepDue.get("ssh_user"));
        assertEquals("pw", alloStepDue.get("ssh_password"));
    }

    @Test
    void seUnExtractNonTrovaNullaLaCatenaSiFermaLi() {
        FakeExecutor fake = new FakeExecutor(Map.of("uno", "file vuoto\n"));

        StepFailedException ex = assertThrows(StepFailedException.class, () -> new ChainRunner(fake).run(chain(
                step("uno", Map.of("conf_path", "(/opt/\\S+)")),
                step("due", Map.of()))));

        assertEquals("step 'uno': extract conf_path non trova «(/opt/\\S+)» nell'output", ex.getMessage());
        assertEquals(1, fake.steps.size(), "lo step 'due' non deve partire");
    }

    @Test
    void ilFallimentoDiUnoStepDiceQualeStepE() {
        // "due" non è tra gli output: il fake lo fa fallire, come un comando con codice diverso da zero.
        FakeExecutor fake = new FakeExecutor(Map.of("uno", "uid=1000(admin)\n"));

        StepFailedException ex = assertThrows(StepFailedException.class, () -> new ChainRunner(fake).run(chain(
                step("uno", Map.of()),
                step("due", Map.of()))));

        assertEquals("step 'due': il comando è terminato con codice 1: non trovato", ex.getMessage());
        assertTrue(ex.getMessage().startsWith("step 'due'"), ex.getMessage());
    }
}
