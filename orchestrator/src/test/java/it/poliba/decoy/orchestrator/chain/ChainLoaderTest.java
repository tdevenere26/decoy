package it.poliba.decoy.orchestrator.chain;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class ChainLoaderTest {

    private static final Path INVALID = Path.of("src/test/resources/chains/invalid");
    /** Le catene vere del gruppo: i test girano dalla cartella del modulo (orchestrator/). */
    private static final Path SCENARIOS = Path.of("../scenarios");

    private final ChainLoader loader = new ChainLoader();

    @Test
    void laCatenaDiEsempioVieneLettaCampoPerCampo() throws Exception {
        Chain chain = loader.load(SCENARIOS.resolve("esempio.yaml"));

        assertEquals("esempio-ssh", chain.scenarioId());
        assertEquals(List.of("srv-backup-01:22"), chain.allowedTargets());
        assertEquals("admin", chain.vars().get("ssh_user"));
        assertEquals(2, chain.steps().size());

        Step.Ssh second = (Step.Ssh) chain.steps().get(1);
        assertEquals("leggi-configurazione", second.id());
        assertEquals("cat ${conf_path}", second.command());
        assertEquals(15, second.timeoutSeconds());
        assertEquals("DB_HOST=(\\S+)", second.extract().get("db_host"));
        assertEquals(new Chain.ExpectedAlert("T1552.001", "ssh"), chain.expected().alerts().get(1));
    }

    /** Ogni catena messa in scenarios/ deve essere valida: una catena rotta fa diventare rossa la CI. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("scenarioFiles")
    void ogniCatenaInScenariosEValida(Path file) {
        assertDoesNotThrow(() -> loader.load(file));
    }

    static Stream<Path> scenarioFiles() throws IOException {
        return Files.list(SCENARIOS).filter(p -> p.toString().endsWith(".yaml")).sorted();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            campo-mancante.yaml         | (radice del file): proprietà richiesta 'expected' non trovata
            timeout-zero.yaml           | /steps/0/timeout_seconds: deve avere un valore minimo di 1
            tipo-sconosciuto.yaml       | /steps/0/type: deve essere il valore costante 'ssh'
            http-metodo-non-valido.yaml | /steps/0/method: non ha un valore nell'enumerazione
            db-campo-mancante.yaml      | proprietà richiesta 'database' non trovata
            db-database-con-parametri.yaml | /steps/0/database: non corrisponde
            errore-di-battitura.yaml    | /steps/0: la proprietà 'timout_seconds' non è definita nello schema
            yaml-rotto.yaml             | YAML non leggibile
            vuoto.yaml                  | il file è vuoto
            target-non-autorizzato.yaml | il target db-prod.internal:5432 non è in allowed_targets
            variabile-usata-prima.yaml  | step 'uno': usa ${conf_path}, che non è ancora stata definita
            variabile-usata-nello-stesso-step.yaml | step 'uno': usa ${conf_path}, che non è ancora stata definita
            extract-due-gruppi.yaml     | deve avere 1 gruppo tra parentesi, ne ha 2
            extract-non-valido.yaml     | l'espressione di utente non è valida
            id-ripetuto.yaml            | step 'uno': id ripetuto
            variabile-ridefinita.yaml   | la variabile ssh_user è già definita
            """)
    void unaCatenaSbagliataVieneRespintaConUnMessaggioChiaro(String file, String expectedFragment) {
        InvalidChainException ex = assertThrows(InvalidChainException.class, () -> loader.load(INVALID.resolve(file)));

        assertTrue(ex.errors().stream().anyMatch(e -> e.contains(expectedFragment)),
                () -> "atteso un errore con «" + expectedFragment + "», trovati: " + ex.errors());
    }
}
