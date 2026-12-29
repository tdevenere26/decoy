package it.poliba.decoy.collector.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class SshAdapterTest {

    private final SshAdapter adapter = new SshAdapter();

    private List<ObjectNode> translateAll() {
        // 7 righe vere del proxy: password sbagliata, comando con exit 7, shell interattiva
        return RealLogs.lines("ssh-events.jsonl").stream()
                .map(l -> adapter.translate(l).orElseThrow()).toList();
    }

    @Test
    void ogniRigaVeraDelProxyDiventaIlTipoGiusto() {
        List<String> got = translateAll().stream().map(e -> e.get("event_type").asString() + " "
                + (e.get("payload").has("state") ? e.get("payload").get("state").asString() : "-")).toList();
        assertEquals(List.of("login_attempt -", "login_success -", "ssh_session_state aperta",
                "ssh_session_state chiusa", "login_success -", "ssh_session_state aperta",
                "ssh_session_state chiusa"), got);
    }

    @Test
    void campiDelComandoConRegistrazione() {
        List<ObjectNode> ev = translateAll();
        ObjectNode open = ev.get(2);
        assertEquals("172.21.0.4", open.get("source_ip").asString());
        assertEquals("SSH-2.0-OpenSSH_9.2p1 Debian-2+deb12u10", open.get("fingerprint").get("ssh_banner").asString());
        assertEquals("admin", open.get("payload").get("username").asString());
        assertEquals("4f43f02a-1a50-4881-a339-0545b86e0edf.cast", open.get("payload").get("recording").asString());
        assertEquals(7, ev.get(3).get("payload").get("exit").asInt());
        // stessa connessione: login, apertura e chiusura hanno lo stesso session_id
        String conn = ev.get(1).get("session_id").asString();
        assertEquals(conn, open.get("session_id").asString());
        assertEquals(conn, ev.get(3).get("session_id").asString());
    }

    @Test
    void loginFallitoConMotivoESenzaPassword() {
        ObjectNode e = translateAll().get(0);
        assertEquals("deploy", e.get("payload").get("username").asString());
        assertEquals("credenziali-errate", e.get("payload").get("reason").asString());
    }

    private static SshAdapter conHoneytoken(HoneytokenCatalog catalog) {
        SshHoneytokenUsers users = new SshHoneytokenUsers();
        users.setHoneytokenUsers(Map.of("svc-backup", "HT-04"));
        return new SshAdapter(users, catalog);
    }

    private static final String LOGIN_SVC = "{\"ts\":\"2026-12-28T10:00:00Z\",\"type\":\"ssh.auth.success\","
            + "\"conn\":\"ssh-9\",\"src_ip\":\"10.89.2.5\",\"client_version\":\"SSH-2.0-OpenSSH_9.6\","
            + "\"username\":\"svc-backup\",\"details\":{}}";

    @Test
    void loginConAccountHoneytokenDiventaUsoDelToken() {
        ObjectNode e = conHoneytoken(id -> Optional.of("web-01:/documenti/accesso-server-backup.txt"))
                .translate(LOGIN_SVC).orElseThrow();
        assertEquals("honeytoken_used", e.get("event_type").asString());
        assertEquals("HT-04", e.get("honeytoken").get("token_id").asString());
        assertEquals("web-01:/documenti/accesso-server-backup.txt", e.get("honeytoken").get("location").asString());
        assertEquals("svc-backup", e.get("payload").get("username").asString());
        assertEquals("ssh-9", e.get("session_id").asString());
    }

    @Test
    void loginFallitoOAltroUtenteNonSonoUsoDelToken() {
        SshAdapter a = conHoneytoken(id -> Optional.of("web-01:/documenti/accesso-server-backup.txt"));
        ObjectNode fallito = a.translate(LOGIN_SVC.replace("ssh.auth.success", "ssh.auth.failed")).orElseThrow();
        assertEquals("login_attempt", fallito.get("event_type").asString());
        assertTrue(fallito.get("honeytoken").isNull());
        ObjectNode admin = a.translate(LOGIN_SVC.replace("svc-backup", "admin")).orElseThrow();
        assertEquals("login_success", admin.get("event_type").asString());
        assertTrue(admin.get("honeytoken").isNull());
    }

    @Test
    void honeytokenRevocatoRestaUnAccessoRegistrato() {
        ObjectNode e = conHoneytoken(id -> Optional.empty()).translate(LOGIN_SVC).orElseThrow();
        assertEquals("login_success", e.get("event_type").asString());
        assertTrue(e.get("honeytoken").isNull());
        assertEquals("HT-04", e.get("payload").get("honeytoken_revoked").asString());
    }

    private static String connessione(String type, String details) {
        return "{\"ts\":\"2026-12-28T10:00:00Z\",\"type\":\"" + type + "\",\"conn\":\"ssh-9\",\"src_ip\":\"10.89.2.5\","
                + "\"client_version\":\"SSH-2.0-x\",\"username\":null,\"details\":" + details + "}";
    }

    @Test
    void inizioEFineDellaConnessione() {
        List<String> stati = List.of(connessione("ssh.connection.open", "{}"),
                        connessione("ssh.connection.close", "{\"reason\":\"chiusura\"}"),
                        connessione("ssh.connection.close", "{\"reason\":\"timeout\"}")).stream()
                .map(l -> adapter.translate(l).orElseThrow().get("payload").get("state").asString()).toList();
        assertEquals(List.of("connessione", "terminata", "timeout"), stati);
    }

    @Test
    void ilSegnaleDiVitaNonEUnEvento() {
        assertTrue(adapter.translate("{\"ts\":\"2026-12-28T10:00:00Z\",\"type\":\"ssh.heartbeat\"}").isEmpty());
    }

    @Test
    void ogniComandoHaUnaTecnica() {
        List<ObjectNode> ev = translateAll();
        assertEquals("T1059.004", ev.get(2).get("mitre_technique").asString()); // comando
        assertTrue(!ev.get(3).hasNonNull("mitre_technique")); // chiusura
        assertTrue(!ev.get(5).hasNonNull("mitre_technique")); // shell appena aperta, nessun comando
    }

    @Test
    void rigaDigitataEOutputDiventanoSshCommand() {
        String base = "{\"ts\":\"2026-12-28T10:00:01Z\",\"type\":\"ssh.%s\",\"conn\":\"ssh-9\","
                + "\"src_ip\":\"10.89.2.5\",\"client_version\":\"SSH-2.0-OpenSSH_9.6\",\"username\":\"admin\","
                + "\"details\":{\"recording\":\"r.cast\",\"stream\":\"%s\",\"seq\":%d,\"text\":\"%s\"}}";
        ObjectNode in = adapter.translate(base.formatted("input", "input", 2, "cat /opt/backup/backup.conf")).orElseThrow();
        ObjectNode out = adapter.translate(base.formatted("output", "output", 3, "DB_HOST=db-prod.internal\\r\\n")).orElseThrow();
        assertEquals("ssh_command", in.get("event_type").asString());
        assertEquals("ssh_command", out.get("event_type").asString());
        assertEquals("ssh-9", in.get("session_id").asString());
        assertEquals("input", in.get("payload").get("stream").asString());
        assertEquals("cat /opt/backup/backup.conf", in.get("payload").get("text").asString());
        assertEquals(2, in.get("payload").get("seq").asInt());
        assertEquals("output", out.get("payload").get("stream").asString());
        assertEquals("DB_HOST=db-prod.internal\r\n", out.get("payload").get("text").asString());
        assertEquals("admin", out.get("payload").get("username").asString());
    }

    @Test
    void tipoSconosciutoRespinto() {
        assertThrows(BadLineException.class, () -> adapter.translate(
                "{\"ts\":\"2026-12-23T10:00:00Z\",\"type\":\"ssh.altro\",\"conn\":\"ssh-1\",\"src_ip\":\"10.0.0.1\",\"details\":{}}"));
    }

    @Test
    void senzaConnessioneRespinta() {
        assertThrows(BadLineException.class, () -> adapter.translate(
                "{\"ts\":\"2026-12-23T10:00:00Z\",\"type\":\"ssh.auth.success\",\"src_ip\":\"10.0.0.1\",\"details\":{}}"));
    }
}
