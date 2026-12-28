package it.poliba.decoy.orchestrator.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.poliba.decoy.orchestrator.LogCapture;
import it.poliba.decoy.orchestrator.chain.Step;
import java.sql.SQLException;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Il messaggio d'errore del DB, senza Docker. Prova che {@code describe} regge una
 * {@link SQLException} senza testo: certe eccezioni SQL hanno {@code getMessage()} nullo e
 * {@code strip()} su null sarebbe un NPE fuori dal contratto di {@link StepFailedException}
 * (lo step SSH ha già questa protezione).
 */
class DbStepExecutorDescribeTest {

    @Test
    void includeSqlstateEMessaggioQuandoCiSono() {
        String out = DbStepExecutor.describe(new SQLException("permesso negato", "42501"));

        assertEquals("DB non riuscito (SQLSTATE 42501): permesso negato", out);
    }

    @Test
    void neiLogRestanoINomiDelleVariabiliNonIValori() {
        // porta chiusa: basta la riga scritta prima di collegarsi
        Step.Db step = new Step.Db("q", "db", "127.0.0.1:1", "${utente}", "${pw}", "gestionale",
                "SELECT '${segreto}'", 2, Map.of());
        try (LogCapture log = new LogCapture()) {
            assertThrows(StepFailedException.class, () -> new DbStepExecutor().execute(step,
                    Map.of("utente", "ruolo-riservato", "pw", "Password-1", "segreto", "Valore-1")));

            assertTrue(log.text().contains("${utente}@127.0.0.1:1/gestionale $ SELECT '${segreto}'"), log.text());
            assertFalse(log.text().contains("ruolo-riservato"), log.text());
            assertFalse(log.text().contains("Password-1"), log.text());
            assertFalse(log.text().contains("Valore-1"), log.text());
        }
    }

    @Test
    void reggeUnMessaggioNulloSenzaNpe() {
        // SQLException con reason null: getMessage() == null. Prima della protezione: NPE.
        String out = DbStepExecutor.describe(new SQLException((String) null, "28P01"));

        assertTrue(out.startsWith("DB non riuscito (SQLSTATE 28P01): "), out);
        assertFalse(out.contains("null"), () -> "niente «null» nel messaggio: " + out);
    }
}
