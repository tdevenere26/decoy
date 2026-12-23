package it.poliba.decoy.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TokenApiTest {

    static final String ADMIN = "admin-token-di-prova-0123456789abcdef";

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
                "{\"type\":\"link\",\"placed_in\":\"prova\"}").statusCode());
    }

    @Test
    void creaERevocaOgniTipo() throws Exception {
        for (String type : new String[] {"credenziale", "link", "segreto"}) {
            HttpResponse<String> r = post("/tokens", ADMIN,
                    "{\"type\":\"" + type + "\",\"placed_in\":\"prova\"}");
            assertEquals(201, r.statusCode());
            String id = JsonMapper.builder().build().readTree(r.body()).get("id").asString();
            assertEquals("prova", catalog.location(id).orElseThrow());
            assertEquals(204, post("/tokens/" + id + "/revoca", ADMIN, "").statusCode());
            assertFalse(catalog.location(id).isPresent());
        }
    }
}
