package it.poliba.decoy.orchestrator.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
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
    void reggeUnMessaggioNulloSenzaNpe() {
        // SQLException con reason null: getMessage() == null. Prima della protezione: NPE.
        String out = DbStepExecutor.describe(new SQLException((String) null, "28P01"));

        assertTrue(out.startsWith("DB non riuscito (SQLSTATE 28P01): "), out);
        assertFalse(out.contains("null"), () -> "niente «null» nel messaggio: " + out);
    }
}
