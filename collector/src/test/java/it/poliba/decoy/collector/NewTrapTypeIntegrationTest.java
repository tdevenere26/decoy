package it.poliba.decoy.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import it.poliba.decoy.collector.adapter.BadLineException;
import it.poliba.decoy.collector.adapter.LogAdapter;
import it.poliba.decoy.collector.correlation.CorrelationService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * RF2 dall'inizio alla fine: una trappola di tipo nuovo (FTP) si aggiunge con un adattatore, una
 * riga in traps.yaml e un token. Il database parte con il vincolo VECCHIO sui quattro tipi, come
 * un volume creato prima di questa modifica: lo aggiorna il collettore all'avvio.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NewTrapTypeIntegrationTest {

    static final String FTP = "ftp-token-di-prova-0123456789abcdefg";

    @Container
    static final PostgreSQLContainer<?> EVENTS_DB = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("decoy_events")
            .withCopyFileToContainer(MountableFile.forHostPath("../collector/db/01_schema.sql"),
                    "/docker-entrypoint-initdb.d/01_schema.sql")
            .withCopyToContainer(Transferable.of("""
                    ALTER TABLE traps DROP CONSTRAINT IF EXISTS traps_trap_type_formato;
                    ALTER TABLE traps DROP CONSTRAINT IF EXISTS traps_trap_type_check;
                    ALTER TABLE traps ADD CONSTRAINT traps_trap_type_check CHECK (trap_type IN ('web','ssh','db','git'));
                    """), "/docker-entrypoint-initdb.d/02_volume_vecchio.sql");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", EVENTS_DB::getJdbcUrl);
        r.add("spring.datasource.username", EVENTS_DB::getUsername);
        r.add("spring.datasource.password", EVENTS_DB::getPassword);
        r.add("decoy.collector.traps-file", () -> "classpath:traps-con-ftp.yaml");
        r.add("decoy.collector.tokens[ftp-01]", () -> FTP);
        r.add("decoy.correlation.enabled", () -> false);
    }

    /** L'adattatore del plugin: righe "ora ip USER nome FAIL|OK". */
    static class FtpAdapter implements LogAdapter {
        @Override
        public String trapType() {
            return "ftp";
        }

        @Override
        public Optional<ObjectNode> translate(String line) {
            String[] f = line.split(" ");
            if (f.length != 5 || !f[2].equals("USER")) {
                throw new BadLineException("non è una riga del server FTP");
            }
            ObjectNode e = JsonMapper.builder().build().createObjectNode();
            e.put("timestamp", f[0]);
            e.put("source_ip", f[1]);
            e.put("event_type", f[4].equals("OK") ? "login_success" : "login_attempt");
            e.putObject("payload").put("username", f[3]);
            return Optional.of(e);
        }
    }

    @TestConfiguration
    static class Plugin {
        @Bean
        FtpAdapter ftpAdapter() {
            return new FtpAdapter();
        }
    }

    @Value("${local.server.port}") int port;
    @Autowired JdbcClient db;
    @Autowired CorrelationService correlation;

    @Test
    void trappolaFtpDallaRigaDiLogAllAllarme() throws Exception {
        StringBuilder righe = new StringBuilder("[");
        for (int i = 0; i < 5; i++) {
            righe.append("{\"log\":\"2026-12-28T10:00:0").append(i).append("Z 172.20.0.6 USER root FAIL\"},");
        }
        righe.append("{\"log\":\"riga sbagliata\"}]");
        HttpResponse<String> r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/ingest"))
                .header("Authorization", "Bearer " + FTP).POST(HttpRequest.BodyPublishers.ofString(righe.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals("{\"accepted\":5,\"duplicates\":0,\"ignored\":0,\"rejected\":1}", r.body());
        correlation.correlate(Instant.parse("2026-12-28T11:00:00Z"));
        assertEquals(List.of("ftp-01 ftp login_attempt 172.20.0.6 [\"ftp-01\"]"), db.sql("""
                SELECT DISTINCT e.trap_id || ' ' || e.trap_type || ' ' || e.event_type || ' ' || a.attacker_ip || ' ' || a.traps
                FROM events e JOIN alarms a ON a.alarm_id = e.alarm_id""").query(String.class).list());
        assertEquals("running", db.sql("SELECT status FROM traps WHERE trap_id = 'ftp-01'").query(String.class).single());
    }

    @Test
    void unTipoMalScrittoRestaRespinto() {
        for (String tipo : List.of("FTP!", "F", "9ftp", "")) {
            assertThrows(DataIntegrityViolationException.class, () ->
                    db.sql("INSERT INTO traps(trap_id, trap_type) VALUES ('xxx-01', ?)").param(tipo).update(), tipo);
        }
    }
}
