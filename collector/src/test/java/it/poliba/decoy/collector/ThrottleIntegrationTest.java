package it.poliba.decoy.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/** RNF5: una sorgente troppo veloce riceve 429 finché non rientra; ritentando non si perde nulla. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ThrottleIntegrationTest {

    static final String WEB = "web-token-di-prova-0123456789abcdef";
    static final String GIT = "git-token-di-prova-0123456789abcdefg";

    @Container
    static final PostgreSQLContainer<?> EVENTS_DB = new PostgreSQLContainer<>("postgres:17")
            .withCopyFileToContainer(MountableFile.forHostPath("../collector/db/01_schema.sql"),
                    "/docker-entrypoint-initdb.d/01_schema.sql");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", EVENTS_DB::getJdbcUrl);
        r.add("spring.datasource.username", EVENTS_DB::getUsername);
        r.add("spring.datasource.password", EVENTS_DB::getPassword);
        r.add("decoy.collector.tokens[web-01]", () -> WEB);
        r.add("decoy.collector.tokens[git-01]", () -> GIT);
        r.add("decoy.collector.max-events-per-second", () -> 100);
        r.add("decoy.collector.max-burst", () -> 200);
        r.add("decoy.correlation.enabled", () -> false);
    }

    @Value("${local.server.port}") int port;
    @Autowired JdbcClient db;
    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> post(String token, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/ingest"))
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String righeWeb(int da, int quante) {
        ArrayNode a = JsonMapper.builder().build().createArrayNode();
        for (int i = da; i < da + quante; i++) {
            a.addObject().put("log", "{\"ts\":\"2026-12-23T10:00:00Z\",\"type\":\"web.logout\",\"src_ip\":\"10.1."
                    + i / 250 + "." + i % 250 + "\",\"details\":{}}");
        }
        return a.toString();
    }

    @Test
    void sorgenteTroppoVeloce429EPoiNienteSiPerde() throws Exception {
        int respinte = 0;
        for (int i = 0; i < 600; i += 150) {
            HttpResponse<String> r = post(WEB, righeWeb(i, 150));
            while (r.statusCode() == 429) {
                respinte++;
                assertTrue(Integer.parseInt(r.headers().firstValue("Retry-After").orElseThrow()) >= 1);
                assertEquals(200, post(GIT, "[]").statusCode()); // le altre sorgenti passano
                Thread.sleep(300);
                r = post(WEB, righeWeb(i, 150));
            }
            assertEquals("{\"accepted\":150,\"duplicates\":0,\"ignored\":0,\"rejected\":0}", r.body());
        }
        assertTrue(respinte > 0);
        assertEquals(600L, db.sql("SELECT count(*) FROM events").query(Long.class).single());
    }
}
