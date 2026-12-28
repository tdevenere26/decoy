package it.poliba.decoy.collector.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class GitAdapterTest {

    private final GitAdapter adapter = new GitAdapter();

    private Optional<ObjectNode> one(String line) {
        return adapter.translate(line);
    }

    @Test
    void cloneVeroDelRepositoryConHoneytoken() {
        // 5 righe vere: challenge 401, info/refs 200, due upload-pack (stesso clone), API con
        // password sbagliata
        List<String> got = RealLogs.lines("git-access.log").stream().map(adapter::translate)
                .map(o -> o.map(e -> e.get("event_type").asString()).orElse("(ignorata)")).toList();
        assertEquals(List.of("auth_denied", "git_access", "(ignorata)", "(ignorata)", "auth_denied"), got);
    }

    @Test
    void campiDelClone() {
        ObjectNode e = one(RealLogs.lines("git-access.log").get(1)).orElseThrow();
        assertEquals("2026-12-23T09:59:12Z", e.get("timestamp").asString());
        assertEquals("172.21.0.6", e.get("source_ip").asString());
        assertEquals("git/2.39.5", e.get("fingerprint").get("user_agent").asString());
        assertEquals("infra/deploy-pipeline", e.get("payload").get("repository").asString());
        assertEquals("clone_o_fetch", e.get("payload").get("action").asString());
        assertEquals("deploy", e.get("payload").get("username").asString());
    }

    @Test
    void loginDalSito() {
        String ok = "10.0.0.9 - - [23/Dec/2026:10:00:00 +0000] \"POST /user/login HTTP/1.1\" 303 0 \"\" \"Mozilla/5.0\"";
        String ko = "10.0.0.9 - - [23/Dec/2026:10:00:01 +0000] \"POST /user/login HTTP/1.1\" 200 9000 \"\" \"Mozilla/5.0\"";
        assertEquals("login_success", one(ok).orElseThrow().get("event_type").asString());
        assertEquals("login_attempt", one(ko).orElseThrow().get("event_type").asString());
    }

    @Test
    void iMillisecondiRestanoNellOrario() {
        String l = "10.0.0.9 - deploy [28/Dec/2026:21:57:31.482 +0100] \"GET /infra/deploy-pipeline/actions HTTP/1.1\" 200 10 \"\" \"x\"";
        assertEquals("2026-12-28T20:57:31.482Z", one(l).orElseThrow().get("timestamp").asString());
    }

    @Test
    void ricognizioneEPush() {
        String nf = "10.0.0.9 - - [23/Dec/2026:10:00:00 +0000] \"GET /.env HTTP/1.1\" 404 10 \"\" \"nikto\"";
        String push = "10.0.0.9 - deploy [23/Dec/2026:10:00:00 +0000] \"GET /infra/deploy-pipeline.git/info/refs?service=git-receive-pack HTTP/1.1\" 200 10 \"\" \"git/2.43\"";
        assertEquals("recon_404", one(nf).orElseThrow().get("event_type").asString());
        assertEquals("push", one(push).orElseThrow().get("payload").get("action").asString());
    }

    @Test
    void pushRifiutatoEUnTentativoELeRigheInterneNonSonoEventi() {
        // 5 righe vere (28/12/2026): deploy, che può solo leggere, prova un push. Gitea lo rifiuta in
        // una richiesta interna (pre-receive, 403), ma alla richiesta di git risponde comunque 200.
        List<Optional<ObjectNode>> got = RealLogs.lines("git-push-rifiutato.log").stream().map(adapter::translate).toList();
        assertEquals(List.of("auth_denied", "git_access", "-", "-", "-"),
                got.stream().map(o -> o.map(e -> e.get("event_type").asString()).orElse("-")).toList());
        ObjectNode push = got.get(1).orElseThrow();
        assertEquals("push", push.get("payload").get("action").asString());
        assertEquals("tentato", push.get("payload").get("outcome").asString());
        assertEquals("172.18.0.3", push.get("source_ip").asString());
    }

    @Test
    void ilCloneNonHaUnEsitoTentato() {
        assertEquals(false, one(RealLogs.lines("git-access.log").get(1)).orElseThrow().get("payload").has("outcome"));
    }

    @Test
    void chiSiFingeGiteaDallaReteRestaUnEvento() {
        // vera anche questa: dalla rete delle esche, con lo stesso user-agent di Gitea
        String l = "172.18.0.3 - - [28/Dec/2026:11:20:18 +0000] \"GET /api/internal/hook/pre-receive/a/b HTTP/1.1\" 405 0 \"\" \"GiteaHttpLib\"";
        assertEquals("172.18.0.3", one(l).orElseThrow().get("source_ip").asString());
    }

    @Test
    void userAgentConVirgoletteNonSpostaIndirizzoEStato() {
        String l = "10.0.0.9 - - [23/Dec/2026:10:00:00 +0000] \"GET /explore HTTP/1.1\" 200 10 \"\" \"x\" \"finto\"";
        ObjectNode e = one(l).orElseThrow();
        assertEquals("10.0.0.9", e.get("source_ip").asString());
        assertEquals(200, e.get("payload").get("status").asInt());
    }

    @Test
    void rigaNonDiAccessLogRespinta() {
        assertThrows(BadLineException.class, () -> adapter.translate("2026/12/23 09:59:12 HTTPRequest [I] router"));
    }
}
