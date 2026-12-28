package it.poliba.decoy.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Riconoscimento della lettura di un honeytoken dal catalogo: una riga di catalogo, nessun nome nel codice. */
class HoneytokenReadTest {

    private static final HoneytokenReads.Place DOC = new HoneytokenReads.Place("HT-01", "/documenti/accesso-db-backup.txt");
    private static final HoneytokenReads.Place DOC4 = new HoneytokenReads.Place("HT-04", "/documenti/note-server.txt");
    private static final HoneytokenReads.Place CONF = new HoneytokenReads.Place("HT-03", "/opt/backup/backup.conf");
    private static final HoneytokenReads.Place REPO = new HoneytokenReads.Place("HT-02", "infra/deploy-pipeline");

    private static ObjectNode event(String type, String payload) {
        JsonMapper json = JsonMapper.builder().build();
        ObjectNode e = json.createObjectNode();
        e.put("event_type", type);
        e.set("payload", json.readTree(payload));
        return e;
    }

    private static String read(String trapType, String eventType, String payload) {
        ObjectNode e = event(eventType, payload);
        HoneytokenReads.mark(e, trapType, List.of(DOC, DOC4, CONF, REPO));
        return e.get("payload").path("honeytoken_read").asString("-") + " " + e.path("mitre_technique").asString("-");
    }

    @Test
    void downloadRiuscitoDelDocumento() {
        String d = "{\"nome\":\"%s\",\"path\":\"/srv/documenti/%s\",\"found\":true,\"bytes\":290,\"source_type\":\"web.download\"}";
        assertEquals("HT-01 T1552.001", read("web", "page_view", d.formatted("accesso-db-backup.txt", "accesso-db-backup.txt")));
        assertEquals("HT-04 T1552.001", read("web", "page_view", d.formatted("note-server.txt", "note-server.txt")));
        String giro = "../documenti/./accesso-db-backup.txt";
        assertEquals("HT-01 T1552.001", read("web", "path_traversal", d.formatted(giro, giro)));
        assertEquals("- -", read("web", "page_view", d.formatted("listino.txt", "listino.txt")));
        assertEquals("- -", read("web", "page_view", d.formatted("vecchio-accesso-db-backup.txt", "vecchio-accesso-db-backup.txt")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"found\":false", "\"found\":true,\"blocked\":true", "\"found\":false,\"error\":\"X\""})
    void downloadNonRiuscitoNonELettura(String esito) {
        assertEquals("- -", read("web", "page_view", "{\"path\":\"/srv/documenti/accesso-db-backup.txt\"," + esito
                + ",\"source_type\":\"web.download\"}"));
    }

    @Test
    void laPaginaOUn404ConLoStessoPercorsoNonSonoDownload() {
        assertEquals("- -", read("web", "recon_404", "{\"path\":\"/documenti/accesso-db-backup.txt\",\"source_type\":\"web.page.notfound\"}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"cat /opt/backup/backup.conf", "grep PASS </opt/backup/backup.conf|cut -d= -f2",
            "P=$(cat '/opt/backup/backup.conf'); psql", "cat /opt//backup/./backup.conf", "scp -f /opt/backup/backup.conf"})
    void comandoSshConIlPercorso(String cmd) {
        String p = JsonMapper.builder().build().createObjectNode().put("command", cmd).put("state", "aperta").toString();
        assertEquals("HT-03 T1552.001", read("ssh", "ssh_session_state", p));
        assertEquals("HT-03 T1552.001", read("ssh", "ssh_command", p)); // anche in un tipo di evento nuovo
    }

    @ParameterizedTest
    @ValueSource(strings = {"cat /opt/backup/backup.conf.old", "cat /mnt/opt/backup/backup.conf", "ls /opt/backup", "id"})
    void comandoSshCheNonLoLegge(String cmd) {
        assertEquals("- -", read("ssh", "ssh_session_state", "{\"command\":\"" + cmd + "\"}"));
    }

    @Test
    void rigaDigitataNellaShellConIlPercorsoELetturaLOutputNo() {
        String p = "{\"stream\":\"%s\",\"seq\":3,\"text\":\"cat /opt/backup/backup.conf\"}";
        assertEquals("HT-03 T1552.001", read("ssh", "ssh_command", p.formatted("input")));
        assertEquals("- -", read("ssh", "ssh_command", p.formatted("output"))); // lo cita l'esca, non lo legge nessuno
    }

    @Test
    void shellInterattivaELoginNonSonoLetture() {
        assertEquals("- -", read("ssh", "ssh_session_state", "{\"command\":null,\"pty\":true}"));
        assertEquals("- -", read("ssh", "login_success", "{\"username\":\"admin\"}"));
        assertEquals("- -", read("ssh", "ssh_command", "{\"command\":\"cat /opt/backup/backup.conf\",\"exit\":1}"));
    }

    @ParameterizedTest
    @CsvSource({
        "GET,/infra/deploy-pipeline,200,true",
        "GET,/infra/deploy-pipeline/commit/0a1b2c,200,true",
        "GET,/INFRA/Deploy-Pipeline/src/branch/main,200,true",
        "GET,/infra/deploy%2Dpipeline/raw/x?ref=a,200,true",
        "GET,/api/v1/repos/infra/deploy-pipeline/commits,200,true",
        "GET,/infra/deploy-pipeline/commit/0a1b2c,404,false",
        "GET,/infra/deploy-pipeline,303,false",
        "GET,/infra/deploy-pipeline-2,200,false",
        "GET,/infra,200,false",
        "GET,/explore/repos?q=/infra/deploy-pipeline/,200,false"})
    void paginaDelRepository(String method, String path, int status, boolean letta) {
        assertEquals(letta ? "HT-02 T1552.001" : "- -", read("git", "page_view",
                "{\"method\":\"" + method + "\",\"path\":\"" + path + "\",\"status\":" + status + "}"));
    }

    @Test
    void ilCloneEUnaLetturaMaRestaT1213IlPushNo() {
        String p = "{\"method\":\"GET\",\"path\":\"/infra/deploy-pipeline.git/info/refs?service=%s\",\"status\":200,\"action\":\"%s\"}";
        assertEquals("HT-02 -", read("git", "git_access", p.formatted("git-upload-pack", "clone_o_fetch")));
        assertEquals("- -", read("git", "git_access", p.formatted("git-receive-pack", "push")));
    }

    @Test
    void ilCampoScrittoDallaSorgenteNonVale() {
        ObjectNode e = event("page_view", "{\"honeytoken_read\":\"HT-01\"}");
        HoneytokenReads.mark(e, "web", List.of(DOC));
        assertFalse(e.get("payload").has("honeytoken_read"));
    }
}
