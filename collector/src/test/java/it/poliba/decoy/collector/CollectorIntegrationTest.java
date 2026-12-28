package it.poliba.decoy.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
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
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CollectorIntegrationTest {

    // token di sola prova (nel laboratorio arrivano dal .env)
    static final String WEB = "web-token-di-prova-0123456789abcdef";
    static final String DB = "db-token-di-prova-0123456789abcdefgh";
    static final String GIT = "git-token-di-prova-0123456789abcdefg";
    static final String SSH = "ssh-token-di-prova-0123456789abcdefg";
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
        r.add("decoy.collector.max-records", () -> 200);
        // la correlazione ha i suoi test (CorrelationIntegrationTest): qui resta spenta, così non
        // modifica gli eventi mentre questi test li contano e li cancellano
        r.add("decoy.correlation.enabled", () -> false);
    }

    @Value("${local.server.port}") int port;
    @Autowired JdbcClient db;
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
}
