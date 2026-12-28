package it.poliba.decoy.orchestrator.run;

import it.poliba.decoy.orchestrator.chain.Step;
import it.poliba.decoy.orchestrator.chain.Template;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

/**
 * Esegue una query su un database PostgreSQL esca, con login a password, usando il driver JDBC
 * (la stessa versione che usa il pannello web, fissata dal BOM nel pom padre).
 *
 * <p>Il risultato viene reso come testo, colonne separate da tabulazione e nessuna intestazione,
 * come {@code psql -tA}: così l'{@code extract} funziona con la stessa espressione regolare a un
 * gruppo degli altri tipi di step. Una connessione nuova per ogni step, come farebbe un attaccante
 * che lancia {@code psql}.
 */
final class DbStepExecutor {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(DbStepExecutor.class);

    String execute(Step.Db step, java.util.Map<String, String> values) throws StepFailedException {
        Target t = Target.parse(step.target());
        String user = Template.render(step.user(), values);
        String query = Template.render(step.query(), values);
        String url = "jdbc:postgresql://" + t.host() + ":" + t.port() + "/" + step.database();
        // il testo della catena, con ${nome} al posto dei valori
        LOG.info("[{}] {}@{}:{}/{} $ {}", step.id(), step.user(), t.host(), t.port(), step.database(),
                snippet(step.query()));

        Properties props = new Properties();
        props.setProperty("user", user);
        props.setProperty("password", Template.render(step.password(), values));
        // tutto lo step (connessione, login, query) deve stare nel tempo massimo: i tre timeout del
        // driver sono in secondi, e setQueryTimeout ferma una query che gira troppo a lungo.
        String seconds = Integer.toString(step.timeoutSeconds());
        props.setProperty("loginTimeout", seconds);
        props.setProperty("connectTimeout", seconds);
        props.setProperty("socketTimeout", seconds);

        try (Connection conn = DriverManager.getConnection(url, props);
                Statement st = conn.createStatement()) {
            st.setQueryTimeout(step.timeoutSeconds());
            try (ResultSet rs = st.executeQuery(query)) {
                return asText(rs);
            }
        } catch (SQLException ex) {
            throw new StepFailedException(describe(ex), ex);
        }
    }

    /**
     * Messaggio dell'errore SQL con lo SQLSTATE (28P01 password sbagliata, 42501 permesso negato,
     * ecc.: utile nei log e al passo 6). Regge un {@code getMessage()} nullo, come fa lo step SSH:
     * certe {@link SQLException} non portano testo e {@code strip()} su null sarebbe un NPE che
     * sfuggirebbe al contratto di {@link StepFailedException}.
     */
    static String describe(SQLException ex) {
        String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage().strip();
        return "DB non riuscito (SQLSTATE " + ex.getSQLState() + "): " + msg;
    }

    /** Righe separate da a-capo, colonne da tabulazione, niente intestazione; null = vuoto. */
    private static String asText(ResultSet rs) throws SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        int cols = meta.getColumnCount();
        StringBuilder sb = new StringBuilder();
        while (rs.next()) {
            for (int i = 1; i <= cols; i++) {
                if (i > 1) {
                    sb.append('\t');
                }
                String v = rs.getString(i);
                sb.append(v == null ? "" : v);
            }
            sb.append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /** Solo l'inizio della query nei log: niente a-capo, niente righe lunghe. */
    private static String snippet(String query) {
        String oneLine = query.replaceAll("\\s+", " ").strip();
        return oneLine.length() <= 60 ? oneLine : oneLine.substring(0, 57) + "...";
    }
}
