package it.poliba.decoy.orchestrator.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.poliba.decoy.orchestrator.chain.Step;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Lo step DB contro un PostgreSQL vero (Testcontainers), come fa l'esca db-trap. Serve Docker acceso.
 * Una tabella minima di clienti basta: il risultato deve diventare testo (tab, niente intestazione),
 * una password sbagliata deve fallire con lo SQLSTATE, e una query troppo lenta deve scadere.
 */
@Testcontainers
class DbStepExecutorTest {

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("gestionale")
            .withUsername("app")
            .withPassword("secret");

    private final DbStepExecutor executor = new DbStepExecutor();

    @BeforeAll
    static void seed() throws Exception {
        try (Connection conn = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
                Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE clienti (id int, nome text)");
            st.execute("INSERT INTO clienti VALUES (1, 'rossi'), (2, 'verdi')");
        }
    }

    private String target() {
        return DB.getHost() + ":" + DB.getFirstMappedPort();
    }

    private Step.Db db(String password, String query, int timeoutSeconds) {
        return new Step.Db("q", "db", target(), DB.getUsername(), password, "gestionale", query, timeoutSeconds, Map.of());
    }

    @Test
    void ilRisultatoDiventaTestoTabColonneSenzaIntestazione() throws Exception {
        String out = executor.execute(db("secret", "SELECT id, nome FROM clienti ORDER BY id", 10), Map.of());

        assertEquals("1\trossi\n2\tverdi", out);
    }

    @Test
    void unContaRestituisceUnSoloValore() throws Exception {
        String out = executor.execute(db("secret", "SELECT count(*) FROM clienti", 10), Map.of());

        assertEquals("2", out);
    }

    @Test
    void unaPasswordSbagliataFallisceConLoSqlstate() {
        StepFailedException ex = assertThrows(StepFailedException.class,
                () -> executor.execute(db("sbagliata", "SELECT 1", 10), Map.of()));

        assertTrue(ex.getMessage().startsWith("DB non riuscito (SQLSTATE 28"), ex.getMessage());
        assertFalse(ex.getMessage().contains("sbagliata"), "la password non deve finire nei messaggi");
    }

    @Test
    void unaQueryTroppoLentaScade() {
        StepFailedException ex = assertThrows(StepFailedException.class,
                () -> executor.execute(db("secret", "SELECT pg_sleep(5)", 1), Map.of()));

        assertTrue(ex.getMessage().startsWith("DB non riuscito (SQLSTATE"), ex.getMessage());
    }
}
