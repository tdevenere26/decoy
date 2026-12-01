package it.poliba.decoy.orchestrator;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** I codici d'uscita sono il contratto con la CI: 0 = verde, altrimenti rosso. */
class MainTest {

    private static final String VALID = "../scenarios/esempio.yaml";
    private static final String INVALID = "src/test/resources/chains/invalid/target-non-autorizzato.yaml";

    @Test
    void validateDiUnaCatenaCorrettaRestituisceZero() {
        assertEquals(Main.OK, Main.execute(new String[] {"validate", VALID}));
    }

    @Test
    void validateRestituisceDueSeAncheUnSoloFileESbagliato() {
        assertEquals(Main.INVALID, Main.execute(new String[] {"validate", VALID, INVALID}));
    }

    @Test
    void runNonContattaNessunoSeLaCatenaNonEValida() {
        assertEquals(Main.INVALID, Main.execute(new String[] {"run", INVALID}));
    }

    @Test
    void unFileCheNonEsisteEUnErroreNonUnCrash() {
        assertEquals(Main.INVALID, Main.execute(new String[] {"validate", "non-esiste.yaml"}));
    }

    @Test
    void unComandoSconosciutoRestituisceDue() {
        assertEquals(Main.INVALID, Main.execute(new String[] {"lancia", VALID}));
    }
}
