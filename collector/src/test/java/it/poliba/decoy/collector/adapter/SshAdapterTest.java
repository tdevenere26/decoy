package it.poliba.decoy.collector.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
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
