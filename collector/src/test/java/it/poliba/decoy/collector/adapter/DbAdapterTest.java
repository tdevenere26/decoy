package it.poliba.decoy.collector.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.poliba.decoy.collector.CollectorProperties;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class DbAdapterTest {

    private static final Map<String, String> PLACES = Map.of(
            "HT-01", "web-01:/documenti/accesso-db-backup.txt",
            "HT-02", "git-01:infra/deploy-pipeline",
            "HT-03", "ssh-01:/opt/backup/backup.conf");

    private final DbAdapter adapter = new DbAdapter(
            new CollectorProperties(Map.of(),
                    Map.of("backup", "HT-01", "ci_deploy", "HT-02", "backup_job", "HT-03"),
                    Set.of("panel_app"), 0, 0, 0),
            id -> Optional.ofNullable(PLACES.get(id)));

    private List<ObjectNode> events() {
        return RealLogs.lines("db-postgres.json").stream()
                .map(adapter::translate).flatMap(Optional::stream).toList();
    }

    @Test
    void dalLogVeroSoloLoginFallitoETreUsiDiHoneytoken() {
        // 120 righe vere: avvio del server, inizializzazione locale, 56 righe del pannello web
        // (panel_app), comandi SQL. Gli eventi dell'attaccante sono 4.
        List<String> got = events().stream().map(e -> e.get("event_type").asString() + " "
                + (e.get("honeytoken").isNull() ? "-" : e.get("honeytoken").get("token_id").asString()))
                .toList();
        assertEquals(List.of("login_attempt -", "honeytoken_used HT-01", "honeytoken_used HT-02",
                "honeytoken_used HT-03"), got);
    }

    @Test
    void usoDiHoneytokenConPosizioneDelCatalogo() {
        ObjectNode e = events().get(3);
        assertEquals("ssh-01:/opt/backup/backup.conf", e.get("honeytoken").get("location").asString());
        assertEquals("172.21.0.6", e.get("source_ip").asString());
        assertEquals("2026-12-23T09:59:12.150Z", e.get("timestamp").asString());
        assertEquals("backup_job", e.get("payload").get("role").asString());
        assertTrue(e.get("payload").get("authenticated").asBoolean());
        assertTrue(e.get("session_id").asString().startsWith("db-"));
    }

    @Test
    void loginFallitoNonEUnUsoDiHoneytokenAncheSeIlRuoloLoE() {
        ObjectNode e = events().get(0);
        assertEquals("backup", e.get("payload").get("role").asString());
        assertEquals("28P01", e.get("payload").get("state_code").asString());
        assertTrue(e.get("honeytoken").isNull());
    }

    @Test
    void honeytokenRevocatoONonNelCatalogoRestaUnaConnessione() {
        // respingere la riga farebbe sparire l'accesso di un attaccante proprio perché ha usato
        // una password revocata
        DbAdapter senzaCatalogo = new DbAdapter(
                new CollectorProperties(Map.of(), Map.of("backup", "HT-01"), Set.of(), 0, 0, 0),
                id -> Optional.empty());
        String line = RealLogs.lines("db-postgres.json").stream()
                .filter(l -> l.contains("connection authorized: user=backup ")).findFirst().orElseThrow();
        ObjectNode e = senzaCatalogo.translate(line).orElseThrow();
        assertEquals("db_connection", e.get("event_type").asString());
        assertTrue(e.get("honeytoken").isNull());
        assertEquals("HT-01", e.get("payload").get("honeytoken_revoked").asString());
    }
}
