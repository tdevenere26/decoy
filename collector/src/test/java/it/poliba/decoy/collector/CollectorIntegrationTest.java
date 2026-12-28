package it.poliba.decoy.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.poliba.decoy.collector.integrity.ChainVerifier;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/**
 * Collettore vero contro un PostgreSQL vero, creato con lo stesso collector/db/01_schema.sql
 * del database eventi del laboratorio.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CollectorIntegrationTest {

    // token di sola prova (nel laboratorio arrivano dal .env)
    static final String WEB = "web-token-di-prova-0123456789abcdef";
    static final String DB = "db-token-di-prova-0123456789abcdefgh";
    static final String GIT = "git-token-di-prova-0123456789abcdefg";
    static final String SSH = "ssh-token-di-prova-0123456789abcdefg";
    static final String HT03 = "ht03-di-prova-7788";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    static final PostgreSQLContainer<?> EVENTS_DB = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("decoy_events")
            .withCopyFileToContainer(MountableFile.forHostPath("../collector/db/01_schema.sql"),
                    "/docker-entrypoint-initdb.d/01_schema.sql");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", EVENTS_DB::getJdbcUrl);
        r.add("spring.datasource.username", EVENTS_DB::getUsername);
        r.add("spring.datasource.password", EVENTS_DB::getPassword);
        r.add("decoy.collector.tokens[web-01]", () -> WEB);
        r.add("decoy.collector.tokens[db-01]", () -> DB);
        r.add("decoy.collector.tokens[git-01]", () -> GIT);
        r.add("decoy.collector.tokens[ssh-01]", () -> SSH);
        r.add("decoy.collector.honeytokens.values[HT-03]", () -> HT03);
        r.add("decoy.collector.max-records", () -> 200);
        r.add("decoy.collector.max-body-bytes", () -> 1048576);
        // la correlazione ha i suoi test (CorrelationIntegrationTest): qui resta spenta, così non
        // modifica gli eventi mentre questi test li contano e li cancellano
        r.add("decoy.correlation.enabled", () -> false);
    }

    @Value("${local.server.port}") int port;
    @Autowired JdbcClient db;
    @Autowired IngestService ingest;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeEach
    void pulisci() {
        db.sql("DELETE FROM events").update();
        db.sql("DELETE FROM sessions").update();
    }

    private static List<String> lines(String name) throws IOException {
        try (InputStream in = CollectorIntegrationTest.class.getResourceAsStream("/log-reali/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
    }

    /** Corpo come lo invia Fluent Bit: [{"log": "riga"}, ...]. */
    private static String body(List<String> lines) {
        ArrayNode a = JSON.createArrayNode();
        lines.forEach(l -> a.addObject().put("log", l));
        return a.toString();
    }

    private HttpResponse<String> post(String token, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/ingest"))
                .header("Content-Type", "application/json").timeout(Duration.ofSeconds(20))
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode json(HttpResponse<String> r) {
        return JSON.readTree(r.body());
    }

    private long count(String where) {
        return db.sql("SELECT count(*) FROM events WHERE " + where).query(Long.class).single();
    }

    @Test
    void senzaTokenOTokenSbagliato401() throws Exception {
        String b = body(lines("web-events.jsonl"));
        assertEquals(401, post(null, b).statusCode());
        assertEquals(401, post("token-sbagliato-ma-lungo-0123456789abcdef", b).statusCode());
        assertEquals(401, post("corto", b).statusCode());
        assertEquals(0, count("true"));
    }

    @Test
    void quattroSorgentiAttive() {
        assertEquals(List.of("db-01", "git-01", "ssh-01", "web-01"),
                db.sql("SELECT trap_id FROM trap_tokens ORDER BY trap_id").query(String.class).list());
    }

    @Test
    void nelDatabaseSoloImprontaDelToken() {
        String h = db.sql("SELECT token_hash FROM trap_tokens WHERE trap_id = 'web-01'").query(String.class).single();
        assertEquals(64, h.length());
        assertTrue(!h.contains(WEB));
    }

    @Test
    void leQuattroEscheConLeRigheVere() throws Exception {
        JsonNode w = json(post(WEB, body(lines("web-events.jsonl"))));
        JsonNode d = json(post(DB, body(lines("db-postgres.json"))));
        JsonNode g = json(post(GIT, body(lines("git-access.log"))));
        JsonNode s = json(post(SSH, body(lines("ssh-events.jsonl"))));
        assertEquals("{\"accepted\":8,\"duplicates\":0,\"ignored\":0,\"rejected\":0}", w.toString());
        assertEquals("{\"accepted\":4,\"duplicates\":0,\"ignored\":116,\"rejected\":0}", d.toString());
        assertEquals("{\"accepted\":3,\"duplicates\":0,\"ignored\":2,\"rejected\":0}", g.toString());
        assertEquals("{\"accepted\":7,\"duplicates\":0,\"ignored\":0,\"rejected\":0}", s.toString());
        assertEquals(8, count("trap_id = 'web-01' AND trap_type = 'web'"));
        assertEquals(4, count("trap_id = 'db-01' AND trap_type = 'db'"));
        assertEquals(3, count("trap_id = 'git-01' AND trap_type = 'git'"));
        assertEquals(7, count("trap_id = 'ssh-01' AND trap_type = 'ssh'"));
        // tre connessioni SSH (password sbagliata, comando, shell): tre sessioni collegate agli eventi
        assertEquals(3L, db.sql("SELECT count(*) FROM sessions WHERE trap_id = 'ssh-01'").query(Long.class).single());
        assertEquals(List.of("HT-01", "HT-02", "HT-03"), db.sql(
                "SELECT honeytoken_id FROM events WHERE event_type = 'honeytoken_used' ORDER BY honeytoken_id")
                .query(String.class).list());
        String status = db.sql("SELECT status FROM traps WHERE trap_id = 'web-01'").query(String.class).single();
        assertEquals("running", status);
    }

    @Test
    void lOrigineLaDecideIlTokenNonLaRiga() throws Exception {
        // una riga del pannello web (con "trap":"web-panel") inviata col token del database:
        // NON diventa un evento web. Per l'adattatore del database non è una riga valida.
        JsonNode r = json(post(DB, body(lines("web-events.jsonl").subList(0, 1))));
        assertEquals(1, r.get("rejected").asInt());
        assertEquals(0, count("true"));
    }

    @Test
    void stessaRigaDueVolteSalvataUnaVolta() throws Exception {
        String b = body(lines("web-events.jsonl").subList(0, 3));
        assertEquals(3, json(post(WEB, b)).get("accepted").asInt());
        JsonNode again = json(post(WEB, b));
        assertEquals(0, again.get("accepted").asInt());
        assertEquals(3, again.get("duplicates").asInt());
        assertEquals(3, count("true"));
    }

    @Test
    void righeSbagliateContateSenzaFermareLeAltre() throws Exception {
        List<String> mix = List.of("non sono json", lines("web-events.jsonl").get(0), "x".repeat(20000));
        JsonNode r = json(post(WEB, body(mix)));
        assertEquals("{\"accepted\":1,\"duplicates\":0,\"ignored\":0,\"rejected\":2}", r.toString());
    }

    @Test
    void rigaChePassaLAdattatoreMaNonLoSchemaRespinta() throws Exception {
        // src_ip non IPv4: l'adattatore la accetta, lo schema evento no
        String l = "{\"ts\":\"2026-12-23T10:00:00Z\",\"type\":\"web.logout\",\"src_ip\":\"999.1.1.1\",\"details\":{}}";
        assertEquals(1, json(post(WEB, body(List.of(l)))).get("rejected").asInt());
        assertEquals(0, count("true"));
    }

    @Test
    void corpoNonArray400() throws Exception {
        assertEquals(400, post(WEB, "{\"log\":\"x\"}").statusCode());
        assertEquals(400, post(WEB, "non json").statusCode());
    }

    @Test
    void troppeRigheOCorpoTroppoGrande413() throws Exception {
        List<String> many = java.util.Collections.nCopies(201, lines("web-events.jsonl").get(0));
        assertEquals(413, post(WEB, body(many)).statusCode());
        assertEquals(413, post(WEB, "[" + " ".repeat(1_048_577) + "]").statusCode());
        assertEquals(0, count("true"));
    }

    @Test
    void laLetturaDiUnHoneytokenRestaScrittaNellEvento() throws Exception {
        post(WEB, body(lines("web-events.jsonl")));
        post(GIT, body(lines("git-access.log")));
        post(SSH, body(lines("ssh-events.jsonl")));
        assertEquals(List.of("git-01 git_access HT-02 T1213.003", "ssh-01 ssh_session_state HT-03 T1552.001",
                "web-01 page_view HT-01 T1552.001"), db.sql("""
                SELECT trap_id || ' ' || event_type || ' ' || (details->>'honeytoken_read') || ' ' || mitre_technique
                FROM events WHERE details ? 'honeytoken_read' ORDER BY 1""".replace(" ? 'h", " ?? 'h"))
                .query(String.class).list());
    }

    @Test
    void laLetturaDiUnTokenRevocatoNonConta() throws Exception {
        db.sql("UPDATE honeytokens SET revoked = true WHERE honeytoken_id = 'HT-01'").update();
        try {
            post(WEB, body(lines("web-events.jsonl")));
            assertEquals(0, count("details->>'honeytoken_read' IS NOT NULL OR mitre_technique = 'T1552.001'"));
        } finally {
            db.sql("UPDATE honeytokens SET revoked = false WHERE honeytoken_id = 'HT-01'").update();
        }
    }

    @Test
    void unTokenAggiuntoAlCatalogoVieneRiconosciutoSenzaToccareIlCodice() throws Exception {
        db.sql("INSERT INTO honeytokens(honeytoken_id, type, placed_in) VALUES ('HT-44', 'credenziale', 'web-01:/documenti/altro.txt')").update();
        try {
            post(WEB, body(List.of("{\"ts\":\"2026-12-23T10:00:00Z\",\"type\":\"web.download\",\"src_ip\":\"10.0.0.1\","
                    + "\"details\":{\"nome\":\"altro.txt\",\"path\":\"/srv/documenti/altro.txt\",\"found\":true}}")));
            assertEquals(1, count("details->>'honeytoken_read' = 'HT-44' AND mitre_technique = 'T1552.001'"));
        } finally {
            db.sql("DELETE FROM honeytokens WHERE honeytoken_id = 'HT-44'").update();
        }
    }

    // --- il log del collettore e le righe ostili (RS17) ---

    private static String webLine(String type, String srcIp, String details) {
        return "{\"ts\":\"2026-12-23T10:00:00Z\",\"type\":\"" + type + "\",\"src_ip\":\"" + srcIp + "\",\"details\":" + details + "}";
    }

    @Test
    void ilLogDelCollettoreNonRipeteIlContenutoDelleRigheRespinte(CapturedOutput out) throws Exception {
        String segreto = "Estate2024-segreta";
        List<String> righe = List.of(
                "password=" + segreto + " non json",
                webLine("web.logout", segreto, "{\"password\":\"" + segreto + "\"}"),
                webLine("web." + segreto, "10.0.0.1", "{}"),
                webLine("web.finto\\n2026-12-23 riga finta\\u001b[2J\\u202e", "10.0.0.1", "{}"),
                "\n2026-12-23 riga finta \u001b[31m");
        assertEquals(5, json(post(WEB, body(righe))).get("rejected").asInt());
        String log = out.getAll();
        assertEquals(5, log.split("riga di web-01 respinta", -1).length - 1, log);
        assertFalse(log.contains(segreto), log);
        assertFalse(log.contains("riga finta"), log);
        assertFalse(log.contains("\u001b[2J") || log.contains("\u202e"), log);
        assertTrue(log.contains("/source_ip"), log);                  // il motivo resta leggibile
        assertTrue(log.contains("tipo di evento web sconosciuto"), log);
    }

    @Test
    void ilCarattereNulNonBloccaLaRaccolta() throws Exception {
        // PostgreSQL non accetta NUL né surrogati spaiati in un jsonb: senza neutralizzarli la richiesta
        // darebbe 500 e Fluent Bit la ripeterebbe all'infinito, fermando la sorgente
        String l = webLine("web.search", "10.0.0.1", "{\"q\":\"a\\u0000b\\ud800c\",\"\\u0000k\":[\"\\u0000\"]}");
        String buona = webLine("web.logout", "10.0.0.2", "{}");
        HttpResponse<String> r = post(WEB, body(List.of(l, buona)));
        assertEquals(200, r.statusCode(), r.body());
        assertEquals(2, json(r).get("accepted").asInt());
        assertEquals(1, count("details->>'q' = 'a\uFFFDb\uFFFDc'"));
    }

    @Test
    void unEventoCheIlDatabaseRifiutaNonFermaGliAltri() throws Exception {
        db.sql("ALTER TABLE events ADD CONSTRAINT prova CHECK (source_ip <> '10.0.0.66')").update();
        try {
            HttpResponse<String> r = post(WEB, body(List.of(webLine("web.logout", "10.0.0.66", "{}"), webLine("web.logout", "10.0.0.2", "{}"))));
            assertEquals("{\"accepted\":1,\"duplicates\":0,\"ignored\":0,\"rejected\":1}", r.body());
        } finally {
            db.sql("ALTER TABLE events DROP CONSTRAINT prova").update();
        }
    }

    @Test
    void unaRafficaComeQuelleDiFluentBitEntraTutta() throws Exception {
        // Fluent Bit 5.2.2 riempie blocchi da circa 2 MB: misurate 10.615 righe in una richiesta. Con un
        // 413 le scarterebbe tutte. Qui max-records è 200 per le altre prove: conta il valore vero.
        java.util.Properties vere = new java.util.Properties();
        try (InputStream in = getClass().getResourceAsStream("/application.properties")) {
            vere.load(in);
        }
        assertTrue(Integer.parseInt(vere.getProperty("decoy.collector.max-records")) >= 40_000);
        assertTrue(Integer.parseInt(vere.getProperty("decoy.collector.max-body-bytes")) >= 8 * 1024 * 1024);
    }

    @Test
    void unEventoRifiutatoInMezzoATantiNonNeFaPerdereAltriEIlConteggioEGiusto() throws Exception {
        db.sql("ALTER TABLE events ADD CONSTRAINT prova CHECK (source_ip <> '10.0.0.66')").update();
        try {
            List<String> righe = new java.util.ArrayList<>();
            for (int i = 0; i < 199; i++) {
                righe.add(webLine("web.logout", "10.0.0." + i, "{}")); // la 66 è rifiutata dal database
            }
            righe.add(righe.get(5));
            assertEquals("{\"accepted\":198,\"duplicates\":1,\"ignored\":0,\"rejected\":1}", post(WEB, body(righe)).body());
            assertEquals(198, count("true"));
            assertEquals(List.of(), ChainVerifier.verify(EVENTS_DB.getJdbcUrl(), EVENTS_DB.getUsername(),
                    EVENTS_DB.getPassword(), java.nio.file.Path.of("/non-esiste")).problems());
        } finally {
            db.sql("ALTER TABLE events DROP CONSTRAINT prova").update();
        }
    }

    @Test
    void misuraDiDiecimilaRigheInUnaRichiesta() {
        List<String> righe = new java.util.ArrayList<>();
        for (int i = 0; i < 10_000; i++) {
            righe.add(webLine("web.login.failed", "10.0." + i / 250 + "." + i % 250, "{\"username\":\"admin\"}"));
        }
        long t = System.nanoTime();
        assertEquals(10_000, ingest.ingest(new Source("web-01", "web"), righe).accepted());
        double s = (System.nanoTime() - t) / 1e9;
        System.out.printf("MISURA raccolta: 10000 righe in %.1f s, %.0f al secondo%n", s, 10_000 / s);
        assertTrue(10_000 / s >= 50);
    }

    @Autowired SchemaUpgrade upgrade;

    @Test
    void unDatabaseCreatoPrimaDiHt04RiceveLaRigaNelCatalogo() {
        db.sql("DELETE FROM honeytokens WHERE honeytoken_id = 'HT-04'").update();
        upgrade.run(null);
        upgrade.run(null); // ripetibile
        assertEquals("web-01:/documenti/accesso-server-backup.txt", db.sql(
                "SELECT placed_in FROM honeytokens WHERE honeytoken_id = 'HT-04'").query(String.class).single());
    }

    private static String ssh(String type, String conn, String user, String details) {
        return "{\"ts\":\"2026-12-28T10:00:00Z\",\"type\":\"" + type + "\",\"conn\":\"" + conn + "\",\"src_ip\":\"10.89.2.5\","
                + "\"client_version\":\"SSH-2.0-x\",\"username\":" + user + ",\"details\":" + details + "}";
    }

    private String stato(String conn) {
        return db.sql("SELECT state_ || CASE WHEN ended_at IS NULL THEN '' ELSE ' (finita)' END FROM sessions WHERE session_id = ?")
                .param(conn).query(String.class).single();
    }

    @Test
    void laSessioneSshAttraversaTuttiGliStati() throws Exception {
        String[][] passi = {{"ssh.connection.open", "null", "{}", "connessione"},
                {"ssh.auth.success", "\"admin\"", "{}", "autenticazione"},
                {"ssh.session.open", "\"admin\"", "{\"command\":\"id\"}", "sessione attiva"},
                {"ssh.session.close", "\"admin\"", "{\"exit\":0}", "sessione attiva"},
                {"ssh.connection.close", "\"admin\"", "{\"reason\":\"chiusura\"}", "chiusura (finita)"}};
        for (String[] p : passi) {
            assertEquals(1, json(post(SSH, body(List.of(ssh(p[0], "ssh-s1", p[1], p[2]))))).get("accepted").asInt(), p[0]);
            assertEquals(p[3], stato("ssh-s1"), p[0]);
        }
        post(SSH, body(List.of(ssh("ssh.connection.open", "ssh-s2", "null", "{}"),
                ssh("ssh.connection.close", "ssh-s2", "null", "{\"reason\":\"timeout\"}"))));
        assertEquals("timeout (finita)", stato("ssh-s2"));
    }

    @Test
    void trappolaSenzaSegnaliRisultaFerma(@Autowired TrapWatch watch) throws Exception {
        db.sql("UPDATE traps SET status = 'stopped', last_signal = NULL, last_seen = NULL").update();
        // il segnale di vita non è un evento, ma basta a dire che la trappola è accesa
        JsonNode r = json(post(WEB, body(List.of("{\"ts\":\"2026-12-28T10:00:00Z\",\"type\":\"web.heartbeat\"}"))));
        assertEquals(1, r.get("ignored").asInt());
        String stato = "SELECT status || ' ' || (last_seen IS NULL) FROM traps WHERE trap_id = 'web-01'";
        assertEquals("running true", db.sql(stato).query(String.class).single());
        assertEquals(List.of(), watch.check());
        db.sql("UPDATE traps SET last_signal = now() - interval '5 minutes' WHERE trap_id = 'web-01'").update();
        assertEquals(List.of("web-01"), watch.check());
        assertEquals("stopped true", db.sql(stato).query(String.class).single());
    }

    @Test
    void nascondereUnaPasswordNonNascondeLaLettura() throws Exception {
        // la password vera sta nello stesso comando che legge il posto di HT-03
        post(SSH, body(List.of(ssh("ssh.session.open", "ssh-l", "\"admin\"",
                "{\"command\":\"MIO_TOKEN=/opt/backup/backup.conf cat x\"}"))));
        assertEquals("HT-03 MIO_TOKEN=[nascosto] cat x", db.sql(
                "SELECT (details->>'honeytoken_read') || ' ' || (details->>'command') FROM events").query(String.class).single());
    }

    @Test
    void neiComandiRestaLeggibileSoloLHoneytoken() throws Exception {
        assertEquals(1L, db.sql("SELECT count(*) FROM honeytokens WHERE honeytoken_id = 'HT-03' AND value = ?")
                .param(TokenRegistry.sha256(HT03)).query(Long.class).single(), "nel catalogo va solo l'impronta");
        post(SSH, body(List.of(ssh("ssh.session.open", "ssh-m", "\"admin\"", "{\"command\":\"PGPASSWORD=" + HT03 + " psql\"}"),
                ssh("ssh.session.open", "ssh-m", "\"admin\"", "{\"command\":\"PGPASSWORD=Password-Vera-1 psql\"}"))));
        assertEquals(List.of("PGPASSWORD=" + HT03 + " psql", "PGPASSWORD=[nascosto] psql"),
                db.sql("SELECT details->>'command' FROM events ORDER BY seq").query(String.class).list());
    }
}
