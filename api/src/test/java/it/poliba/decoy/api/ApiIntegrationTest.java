package it.poliba.decoy.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiIntegrationTest {
    static final String CAST = "11111111-2222-3333-4444-555555555555.cast";
    static final String EXEC_CAST = "22222222-2222-3333-4444-555555555555.cast";

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17")
            .withCopyFileToContainer(MountableFile.forHostPath("../collector/db/01_schema.sql"),
                    "/docker-entrypoint-initdb.d/01_schema.sql");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws IOException {
        Path dir = Files.createTempDirectory("rec");
        Files.writeString(dir.resolve(CAST), """
                {"version":2,"width":80,"height":24}
                [0.1,"o","\\u001b[31mciao<script>\\u001b[0m"]
                [0.2,"i","ls"]
                [1]
                [0.25,"o",42]
                [0.26,"o","\\u001b]0;titolo mai chiuso\\ndopo-osc"]
                [0.3,"o"
                """);
        // ssh utente@host "comando": il comando sta solo nell'intestazione (AsciicastWriter)
        Files.writeString(dir.resolve(EXEC_CAST), """
                {"version":2,"width":80,"height":24,"command":"cat \\u001b[31m/opt/backup/backup.conf"}
                [0.1,"o","DB_USER=backup_job"]
                {"command":"riga aggiunta dopo"}
                """);
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
        r.add("DECOY_API_USER", () -> "test");
        r.add("DECOY_API_PASSWORD", () -> "solo-per-test");
        r.add("decoy.recordings-dir", dir::toString);
    }

    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    private final HttpClient http = HttpClient.newHttpClient();

    private HttpRequest.Builder request(String path) {
        String basic = Base64.getEncoder().encodeToString("test:solo-per-test".getBytes());
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Basic " + basic);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(request(path).timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private void insertEvent() {
        // il datasource dell'API e' in sola lettura: per preparare i dati lo si disattiva qui
        jdbc.execute((java.sql.Connection c) -> {
            c.setReadOnly(false);
            try (var st = c.prepareStatement("""
                    INSERT INTO events(event_id, timestamp_, trap_id, trap_type, event_type, source_ip, details)
                    VALUES (?::uuid, now(), 'web-01', 'web', 'page_view', '10.0.0.9', '{}')""")) {
                st.setString(1, UUID.randomUUID().toString());
                st.executeUpdate();
            }
            return null;
        });
    }

    @Test void anonimoRespinto() throws Exception {
        for (String path : new String[] {"/api/events", "/api/stream", "/api/recordings/" + CAST}) {
            var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build();
            assertEquals(401, http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode(), path);
        }
    }

    @Test void lettureDalDatabase() throws Exception {
        insertEvent();
        assertTrue(get("/api/events").body().contains("page_view"));
        assertTrue(get("/api/traps").body().contains("web-01"));
        var tokens = get("/api/tokens").body();
        assertTrue(tokens.contains("HT-01"));
        assertFalse(tokens.contains("\"value\""));
        assertEquals(200, get("/api/alarms").statusCode());
        assertEquals(200, get("/api/sessions").statusCode());
    }

    @Test void filtriEDettaglioAllarme() throws Exception {
        insertEvent();
        assertEquals("[]", get("/api/events?trap=ssh-01").body());
        assertTrue(get("/api/events?trap=web-01&limit=1").body().contains("page_view"));
        assertEquals("[]", get("/api/events?since=2999-01-01T00:00:00Z").body());
        assertEquals(400, get("/api/events?since=ieri").statusCode());
        assertEquals(404, get("/api/alarms/00000000-0000-0000-0000-000000000000").statusCode());
    }

    @Test void replayInerte() throws Exception {
        String body = get("/api/recordings/" + CAST).body();
        assertTrue(body.contains("ciao<script>"));
        assertFalse(body.contains("\\u001"));
        // righe con un'altra forma ([1], testo non stringa) saltate; OSC mai chiuso: il testo dopo resta
        assertTrue(body.contains("dopo-osc"), body);
        assertEquals(400, get("/api/recordings/altro.txt").statusCode());
        assertEquals(404, get("/api/recordings/00000000-0000-0000-0000-000000000000.cast").statusCode());
    }

    @Test void replayMostraIlComandoDiretto() throws Exception {
        String body = get("/api/recordings/" + EXEC_CAST).body();
        // primo elemento, ripulito dalle sequenze del terminale; solo la prima riga e' l'intestazione
        assertTrue(body.startsWith("[{\"time\":0.0,\"type\":\"c\",\"text\":\"cat /opt/backup/backup.conf\"}"), body);
        assertTrue(body.contains("DB_USER=backup_job"), body);
        assertFalse(body.contains("riga aggiunta dopo"), body);
        // in una shell interattiva l'intestazione non ha un comando: nessun elemento in piu'
        assertFalse(get("/api/recordings/" + CAST).body().contains("\"type\":\"c\""));
    }

    @Test void riepilogoPerTrappola() throws Exception {
        insertEvent();
        String body = get("/api/stats").body();
        // web-01 ha almeno l'evento appena inserito; le altre trappole compaiono anche senza eventi
        assertTrue(body.matches("(?s).*\\{\"trapId\":\"web-01\",\"trapType\":\"web\",\"interactions\":[1-9][0-9]*,.*"), body);
        assertTrue(body.contains("\"trapId\":\"git-01\""), body);
        assertEquals(401, http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/stats")).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test void eventoArrivaInPush() throws Exception {
        var response = http.send(request("/api/stream").build(), HttpResponse.BodyHandlers.ofLines());
        var first = CompletableFuture.supplyAsync(
                () -> response.body().filter(l -> l.startsWith("data:") && l.contains("page_view")).findFirst().orElseThrow());
        insertEvent();
        assertTrue(first.get(3, TimeUnit.SECONDS).contains("page_view"));
    }

    @Test void allarmeNuovoArrivaInPush() throws Exception {
        var response = http.send(request("/api/stream").build(), HttpResponse.BodyHandlers.ofLines());
        var id = java.util.UUID.randomUUID().toString();
        var pushed = CompletableFuture.supplyAsync(
                () -> response.body().filter(l -> l.startsWith("data:") && l.contains(id)).findFirst().orElseThrow());
        jdbc.execute((java.sql.Connection c) -> {
            c.setReadOnly(false);
            try (var st = c.prepareStatement(
                    "INSERT INTO alarms(alarm_id, attacker_ip, path_, techniques) VALUES (?::uuid, '10.0.0.9', '[]', '[]')")) {
                st.setString(1, id);
                st.executeUpdate();
            }
            return null;
        });
        assertTrue(pushed.get(3, TimeUnit.SECONDS).contains("10.0.0.9"));
    }
}
