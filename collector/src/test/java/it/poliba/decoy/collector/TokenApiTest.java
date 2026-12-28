package it.poliba.decoy.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TokenApiTest {

    static final String ADMIN = "admin-token-di-prova-0123456789abcdef";
    static final String WEB_TOKEN = "web-token-di-prova-0123456789abcdef";
    static final String DB_TOKEN = "db-token-di-prova-0123456789abcdefgh";
    static final String GIT_TOKEN = "git-token-di-prova-0123456789abcdefg";

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17")
            .withCopyFileToContainer(MountableFile.forHostPath("../collector/db/01_schema.sql"),
                    "/docker-entrypoint-initdb.d/01_schema.sql");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
        r.add("decoy.collector.admin-token", () -> ADMIN);
        r.add("decoy.collector.tokens[web-01]", () -> WEB_TOKEN);
        r.add("decoy.collector.tokens[db-01]", () -> DB_TOKEN);
        r.add("decoy.collector.tokens[git-01]", () -> GIT_TOKEN);
        r.add("decoy.correlation.enabled", () -> false);
    }

    @Value("${local.server.port}") int port;
    @Autowired JdbcHoneytokenCatalog catalog;
    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> post(String path, String token, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void senzaTokenGiusto401() throws Exception {
        assertEquals(401, post("/tokens", "sbagliato",
                "{\"type\":\"link\",\"placed_in\":\"web-01:/documenti/prova.txt\"}").statusCode());
    }

    @Test
    void creaERevocaOgniTipo() throws Exception {
        for (String type : new String[] {"credenziale", "link", "segreto"}) {
            HttpResponse<String> r = post("/tokens", ADMIN,
                    "{\"type\":\"" + type + "\",\"placed_in\":\"web-01:/documenti/prova.txt\"}");
            assertEquals(201, r.statusCode());
            String id = JsonMapper.builder().build().readTree(r.body()).get("id").asString();
            assertEquals("web-01:/documenti/prova.txt", catalog.location(id).orElseThrow());
            assertEquals(204, post("/tokens/" + id + "/revoca", ADMIN, "").statusCode());
            assertFalse(catalog.location(id).isPresent());
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired JdbcClient db;

    @BeforeEach
    void pulisci() {
        db.sql("DELETE FROM events").update();
        db.sql("DELETE FROM honeytokens WHERE honeytoken_id > 'HT-10' OR honeytoken_id LIKE 'HT-___%'").update();
    }

    private static String nuovo(String type, String placedIn) {
        return JSON.createObjectNode().put("type", type).put("placed_in", placedIn).toString();
    }

    private HttpResponse<String> crea(String type, String placedIn) throws Exception {
        return post("/tokens", ADMIN, nuovo(type, placedIn));
    }

    private void ingest(String token, String line) throws Exception {
        HttpResponse<String> r = post("/ingest", token, JSON.createArrayNode().add(JSON.createObjectNode().put("log", line)).toString());
        assertEquals("{\"accepted\":1,\"duplicates\":0,\"ignored\":0,\"rejected\":0}", r.body());
    }

    @Test
    void senzaTokenGiusto401AncheConUnCorpoSbagliato() throws Exception {
        assertEquals(401, post("/tokens", "sbagliato", "non json").statusCode());
        assertEquals(400, post("/tokens", ADMIN, "non json").statusCode());
        assertEquals(400, post("/tokens", ADMIN, "[]").statusCode());
    }

    @Test
    void ilPostoDeveEssereInUnaTrappolaCheEsiste() throws Exception {
        // senza "trappola:posto" né la lettura né l'uso del token si potrebbero attribuire
        for (String posto : new String[] {"prova", "web-77:/x", ":/x", "web-01:", "web-01: ", "web-01:/a\nb", "web-01:/" + "x".repeat(50)}) {
            HttpResponse<String> r = crea("credenziale", posto);
            assertEquals(400, r.statusCode(), posto);
            assertTrue(r.body().contains("errore"), posto);
        }
        assertEquals(201, crea("credenziale", "web-01:/" + "x".repeat(42)).statusCode()); // 50 in tutto
    }

    @Test
    void dopoHt99SiFermaConUnMotivoSenzaRiusareUnNumero() throws Exception {
        db.sql("INSERT INTO honeytokens(honeytoken_id, type, placed_in) VALUES ('HT-99', 'segreto', 'web-01:/x')").update();
        HttpResponse<String> r = crea("segreto", "web-01:/y");
        assertEquals(409, r.statusCode());
        assertTrue(r.body().contains("HT-99"), r.body());
    }

    @Test
    void creazioniContemporaneeTutteRiuscite() throws Exception {
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(8)) {
            var esiti = new java.util.ArrayList<java.util.concurrent.Future<HttpResponse<String>>>();
            for (int i = 0; i < 24; i++) {
                esiti.add(pool.submit(() -> crea("segreto", "git-01:infra/x")));
            }
            var id = new java.util.HashSet<String>();
            for (var e : esiti) {
                assertEquals(201, e.get().statusCode());
                id.add(JSON.readTree(e.get().body()).get("id").asString());
            }
            assertEquals(24, id.size());
        }
    }

    @Test
    void lElencoNonMostraIlValore() throws Exception {
        String valore = JSON.readTree(crea("segreto", "web-01:/y").body()).get("value").asString();
        String elenco = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/tokens"))
                .header("Authorization", "Bearer " + ADMIN).build(), HttpResponse.BodyHandlers.ofString()).body();
        assertTrue(elenco.contains("web-01:/y"));
        assertFalse(elenco.contains(valore) || elenco.contains(TokenRegistry.sha256(valore)) || elenco.contains("value"));
    }

    @Test
    void revocaDiUnTokenCheNonEsiste404() throws Exception {
        assertEquals(404, post("/tokens/HT-98/revoca", ADMIN, "").statusCode());
    }

    @Test
    void lUsoDiUnTokenRevocatoRestaRegistratoMaNonEPiuUnHoneytoken() throws Exception {
        String riga;
        try (var in = getClass().getResourceAsStream("/log-reali/db-postgres.json")) {
            riga = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).lines()
                    .filter(l -> l.contains("connection authorized: user=backup ")).findFirst().orElseThrow();
        }
        assertEquals(204, post("/tokens/HT-01/revoca", ADMIN, "").statusCode());
        try {
            ingest(DB_TOKEN, riga);
        } finally {
            db.sql("UPDATE honeytokens SET revoked = false WHERE honeytoken_id = 'HT-01'").update();
        }
        assertEquals("db_connection - HT-01", db.sql("SELECT event_type || ' ' || coalesce(honeytoken_id, '-') || ' ' || (details->>'honeytoken_revoked') FROM events")
                .query(String.class).single());
    }

    @Test
    void ilLinkApertoSulPannelloOSuGiteaEUnUso() throws Exception {
        JsonNode link = JSON.readTree(crea("link", "web-01:/documenti/prova.txt").body());
        String v = link.get("value").asString();
        String web = "{\"ts\":\"2026-12-23T10:00:0%dZ\",\"type\":\"%s\",\"src_ip\":\"10.0.0.1\",\"details\":{\"path\":\"%s\"}}";
        ingest(WEB_TOKEN, web.formatted(1, "web.page.notfound", "/" + v));
        ingest(WEB_TOKEN, web.formatted(2, "web.access.denied", "/r/" + v + "/x"));
        ingest(GIT_TOKEN, "10.0.0.1 - - [23/Dec/2026:10:00:03 +0000] \"GET /" + v + "?a=1 HTTP/1.1\" 404 10 \"\" \"curl\"");
        ingest(WEB_TOKEN, web.formatted(4, "web.page.notfound", "/" + "A".repeat(32)));   // lungo uguale, ma non è un token
        assertEquals(204, post("/tokens/" + link.get("id").asString() + "/revoca", ADMIN, "").statusCode());
        ingest(WEB_TOKEN, web.formatted(5, "web.page.notfound", "/" + v));
        String id = link.get("id").asString();
        assertEquals(java.util.List.of("honeytoken_used " + id + " recon_404", "honeytoken_used " + id + " auth_denied",
                "honeytoken_used " + id + " recon_404", "recon_404 - -", "recon_404 - -"), db.sql("""
                SELECT event_type || ' ' || coalesce(honeytoken_id, '-') || ' ' || coalesce(details->>'seen_as', '-')
                FROM events ORDER BY timestamp_""").query(String.class).list());
        // aprire un link non è usare un account valido: nessuna tecnica, invece di T1078
        assertEquals(0L, db.sql("SELECT count(*) FROM events WHERE mitre_technique IS NOT NULL").query(Long.class).single());
        // il valore resta solo nel percorso richiesto dall'attaccante; nel catalogo c'è l'impronta
        assertEquals(TokenRegistry.sha256(v), db.sql("SELECT value FROM honeytokens WHERE honeytoken_id = ?").param(id).query(String.class).single());
    }
}
