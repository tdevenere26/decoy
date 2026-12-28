package it.poliba.decoy.orchestrator.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.poliba.decoy.orchestrator.LogCapture;
import it.poliba.decoy.orchestrator.chain.Chain;
import it.poliba.decoy.orchestrator.chain.Step;
import java.time.Instant;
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

        RunReport report = new ChainRunner(fake).run(chain(
                step("uno", Map.of("conf_path", "(/opt/backup/[a-z]+\\.conf)")),
                step("due", Map.of("db_host", "DB_HOST=(\\S+)"))));

        assertEquals(RunReport.DONE, report.result());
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

        RunReport report = new ChainRunner(fake).run(chain(
                step("uno", Map.of("conf_path", "(/opt/\\S+)")),
                step("due", Map.of())));

        assertEquals("step 'uno': extract conf_path non trova «(/opt/\\S+)» nell'output", report.error());
        assertEquals(RunReport.FAILED, report.result());
        assertEquals(1, fake.steps.size(), "lo step 'due' non deve partire");
    }

    @Test
    void ilFallimentoDiUnoStepDiceQualeStepE() {
        // "due" non è tra gli output: il fake lo fa fallire, come un comando con codice diverso da zero.
        FakeExecutor fake = new FakeExecutor(Map.of("uno", "uid=1000(admin)\n"));

        RunReport report = new ChainRunner(fake).run(chain(
                step("uno", Map.of()),
                step("due", Map.of())));

        assertEquals("step 'due': il comando è terminato con codice 1: non trovato", report.error());
        assertEquals(RunReport.FAILED, report.result());
    }

    @Test
    void ilRapportoElencaTuttiGliStepConLEsito() {
        FakeExecutor fake = new FakeExecutor(Map.of("uno", "ok"));

        RunReport report = new ChainRunner(fake).run(chain(
                step("uno", Map.of()), step("due", Map.of()), step("tre", Map.of())));

        assertEquals("prova", report.scenario());
        assertEquals(List.of("uno", "due", "tre"), report.steps().stream().map(RunReport.StepResult::id).toList());
        assertEquals(List.of(RunReport.DONE, RunReport.FAILED, RunReport.NOT_RUN),
                report.steps().stream().map(RunReport.StepResult::result).toList());
        assertEquals("il comando è terminato con codice 1: non trovato", report.steps().get(1).error());
        assertNull(report.steps().get(2).start(), "uno step mai partito non ha orari");
        assertFalse(Instant.parse(report.end()).isBefore(Instant.parse(report.start())));
    }

    /** chain_run_id nel database eventi è varchar(20): un UUID intero (36 caratteri) non ci sta. */
    @Test
    void ilRunIdSonoVentiCifreEsadecimaliDiverseOgniVolta() {
        Chain c = chain(step("uno", Map.of()));
        String first = new ChainRunner(new FakeExecutor(Map.of("uno", ""))).run(c).runId();
        String second = new ChainRunner(new FakeExecutor(Map.of("uno", ""))).run(c).runId();

        assertTrue(first.matches("[0-9a-f]{20}"), first);
        assertNotEquals(first, second);
    }

    @Test
    void deiValoriEstrattiSiScrivonoSoloNomeELunghezza() {
        try (LogCapture log = new LogCapture()) {
            new ChainRunner(new FakeExecutor(Map.of("uno", "DB_PASSWORD=Segreta-77\n")))
                    .run(chain(step("uno", Map.of("db_pw", "DB_PASSWORD=(\\S+)"))));

            assertTrue(log.text().contains("[uno] estratto db_pw (10 caratteri)"), log.text());
            assertFalse(log.text().contains("Segreta-77"), log.text());
        }
    }

    private static Chain chainWithSecret() {
        return new Chain("prova", "prova", List.of("srv-backup-01:22"), Map.of("ssh_password", "Segreta-77"),
                List.of(step("uno", Map.of())), new Chain.Expected(List.of()));
    }

    @Test
    void iMessaggiDErroreNonContengonoIValoriDelleVariabili() {
        StepExecutor leaky = (step, values) -> {
            throw new StepFailedException("psql: password " + values.get("ssh_password") + " rifiutata");
        };

        RunReport report = new ChainRunner(leaky).run(chainWithSecret());

        assertEquals("step 'uno': psql: password ${ssh_password} rifiutata", report.error());
        assertEquals("psql: password ${ssh_password} rifiutata", report.steps().get(0).error());
    }

    @Test
    void unEccezioneNonPrevistaEIlFallimentoDelloStep() {
        StepExecutor broken = (step, values) -> {
            throw new IllegalStateException("stato di " + values.get("ssh_password"));
        };

        RunReport report = new ChainRunner(broken).run(chainWithSecret());

        assertEquals("step 'uno': errore imprevisto (IllegalStateException): stato di ${ssh_password}", report.error());
    }

    /** Java esaurisce lo stack con alternative ripetute su testi lunghi: è un Error, non un'eccezione. */
    @Test
    void unEspressioneTroppoPesanteEIlFallimentoDelloStep() {
        RunReport report = new ChainRunner(new FakeExecutor(Map.of("uno", "ab".repeat(500_000))))
                .run(chain(step("uno", Map.of("v", "((?:a|b)*)c"))));

        assertEquals("step 'uno': extract v: espressione troppo pesante per questo output", report.error());
    }
}
