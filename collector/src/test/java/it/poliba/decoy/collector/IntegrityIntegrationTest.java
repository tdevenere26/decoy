package it.poliba.decoy.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.poliba.decoy.collector.correlation.CorrelationService;
import it.poliba.decoy.collector.integrity.AnchorFile;
import it.poliba.decoy.collector.integrity.AnchorService;
import it.poliba.decoy.collector.integrity.ChainVerifier;
import it.poliba.decoy.collector.integrity.EventChain;
import it.poliba.decoy.collector.integrity.RetentionService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/**
 * Catena d'integrità (RS6) e conservazione (RS15) su PostgreSQL vero. Le manomissioni sono fatte
 * in SQL, come le farebbe chi ha preso il database; il giudizio lo dà lo stesso verificatore del
 * comando "verifica".
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class IntegrityIntegrationTest {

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
        r.add("decoy.correlation.enabled", () -> false);
    }

    static final Instant T0 = Instant.parse("2026-12-23T10:00:00Z");
    static final Source WEB = new Source("web-01", "web");

    @Autowired JdbcClient db;
    @Autowired IngestService ingest;
    @Autowired EventChain chain;
    @Autowired CorrelationService correlation;
    @Autowired PlatformTransactionManager tx;
    @TempDir Path dir;
    private AnchorFile anchors;
    private int n;

    @BeforeEach
    void pulisci() {
        db.sql("DELETE FROM events").update();
        db.sql("DELETE FROM alarms").update();
        db.sql("DELETE FROM sessions").update();
        anchors = new AnchorFile(dir.toString());
    }

    private void eventi(int quanti) {
        List<String> righe = new ArrayList<>();
        for (int i = 0; i < quanti; i++, n++) {
            righe.add("{\"ts\":\"" + T0.plusSeconds(n).plusNanos(123456789) + "\",\"type\":\"web.search\",\"src_ip\":\"10.0.0.1\","
                    + "\"user_agent\":\"prova\",\"details\":{\"z\":1.50,\"q\":\"città \\u001b " + n + "\",\"a\":{\"y\":null,\"b\":[1,2]}}}");
        }
        assertEquals(quanti, ingest.ingest(WEB, righe).accepted());
    }

    private void ancora(Instant quando) {
        new AnchorService(db, tx, anchors, Clock.fixed(quando, ZoneOffset.UTC)).anchor();
    }

    private void conserva(Duration quanto, Instant adesso) {
        new RetentionService(db, tx, anchors, Clock.fixed(adesso, ZoneOffset.UTC), quanto).clean();
    }

    private List<String> problemi() throws Exception {
        return ChainVerifier.verify(EVENTS_DB.getJdbcUrl(), EVENTS_DB.getUsername(), EVENTS_DB.getPassword(), dir).problems();
    }

    private long seq(int offset) {
        return db.sql("SELECT seq FROM events ORDER BY seq OFFSET ? LIMIT 1").param(offset).query(Long.class).single();
    }

    @Test
    void catenaIntegraAncheDopoLaCorrelazione() throws Exception {
        eventi(10);
        ancora(T0);
        eventi(3);
        db.sql("UPDATE events SET event_type = event_type").update();
        assertEquals(List.of(), problemi());
        correlation.correlate(T0.plusSeconds(100_000)); // cambia correlated e alarm_id: non fanno parte dell'evento
        assertEquals(List.of(), problemi());
        assertEquals(13L, db.sql("SELECT count(DISTINCT hash) FROM events WHERE length(hash) = 64 AND length(prev_hash) = 64").query(Long.class).single());
    }

    @Test
    void invioRipetutoNonRompeLaCatena() throws Exception {
        String r = "{\"ts\":\"2026-12-23T10:00:00Z\",\"type\":\"web.logout\",\"src_ip\":\"10.0.0.1\",\"details\":{}}";
        ingest.ingest(WEB, List.of(r, r));
        eventi(2);
        ingest.ingest(WEB, List.of(r));
        eventi(2);
        assertEquals(List.of(), problemi());
    }

    @Test
    void inserimentiContemporaneiUnaCatenaSola() throws Exception {
        try (var pool = Executors.newFixedThreadPool(6)) {
            List<Future<?>> f = new ArrayList<>();
            for (int t = 0; t < 6; t++) {
                int k = t;
                f.add(pool.submit(() -> ingest.ingest(WEB, java.util.stream.IntStream.range(0, 40).mapToObj(i ->
                        "{\"ts\":\"2026-12-23T10:00:00Z\",\"type\":\"web.logout\",\"src_ip\":\"10.0." + k + "." + i + "\",\"details\":{}}").toList())));
            }
            for (Future<?> x : f) {
                x.get();
            }
        }
        assertEquals(240L, db.sql("SELECT count(*) FROM events").query(Long.class).single());
        assertEquals(List.of(), problemi());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "source_ip = '10.9.9.9'", "timestamp_ = timestamp_ + interval '1 microsecond'", "event_type = 'logout'",
        "details = details || '{\"q\":\"altro\"}'", "fingerprint = NULL", "mitre_technique = 'T1190'",
        "honeytoken_id = 'HT-01'", "trap_id = 'git-01'", "seq = seq + 1000", "hash = repeat('0', 64)", "hash = NULL"})
    void unUpdateSiScopre(String modifica) throws Exception {
        eventi(6);
        db.sql("UPDATE events SET " + modifica + " WHERE seq = " + seq(3)).update();
        assertTrue(!problemi().isEmpty(), modifica);
    }

    @Test
    void unaCancellazioneNelMezzoSiScopre() throws Exception {
        eventi(6);
        db.sql("DELETE FROM events WHERE seq = " + seq(2)).update();
        assertEquals(1, problemi().size());
    }

    @Test
    void cancellareIPrimiEventiSiScopre() throws Exception {
        eventi(6);
        db.sql("DELETE FROM events WHERE seq <= " + seq(1)).update();
        assertEquals(1, problemi().size());
    }

    @Test
    void laCodaTroncataSiScopreConLAncoraAncheSeArrivanoAltriEventi() throws Exception {
        eventi(6);
        ancora(T0);
        db.sql("DELETE FROM events WHERE seq >= " + seq(3)).update();
        assertTrue(problemi().toString().contains("ancora"), problemi().toString());
        eventi(3); // la catena riparte dall'ultimo rimasto ed è coerente: solo l'ancora lo dice
        assertTrue(problemi().toString().contains("ancora"), problemi().toString());
    }

    @Test
    void svuotareTuttoSiScopre() throws Exception {
        eventi(3);
        ancora(T0);
        db.sql("DELETE FROM events").update();
        assertTrue(!problemi().isEmpty());
        eventi(2);
        assertTrue(!problemi().isEmpty());
    }

    @Test
    void riscrivereTuttaLaCatenaSiScopreConLAncora() throws Exception {
        eventi(5);
        ancora(T0);
        db.sql("UPDATE events SET source_ip = '10.9.9.9' WHERE seq = " + seq(1)).update();
        db.sql("UPDATE events SET hash = NULL, prev_hash = NULL").update();
        chain.sealAll(); // chi manomette conosce l'algoritmo e ricalcola ogni impronta
        assertTrue(problemi().toString().contains("ancora"), problemi().toString());
    }

    @Test
    void unDatabaseCreatoPrimaDellaCatenaVieneSigillatoUnaVoltaSola() throws Exception {
        eventi(4);
        db.sql("UPDATE events SET hash = NULL, prev_hash = NULL").update();
        chain.sealIfNew(anchors);
        assertEquals(List.of(), problemi());
        ancora(T0);
        // con un'ancora già presente, impronte sparite sono una manomissione: non si rifanno
        db.sql("UPDATE events SET hash = NULL, prev_hash = NULL").update();
        chain.sealIfNew(anchors);
        assertTrue(!problemi().isEmpty());
    }

    @Test
    void lAncoraSiAggiungeSoloSeCEQualcosaDiNuovo() throws Exception {
        ancora(T0);
        eventi(2);
        ancora(T0.plusSeconds(1));
        ancora(T0.plusSeconds(2));
        assertEquals(1, Files.readAllLines(dir.resolve("anchors.jsonl")).size());
        eventi(1);
        ancora(T0.plusSeconds(3));
        assertEquals(2, Files.readAllLines(dir.resolve("anchors.jsonl")).size());
    }

    @Test
    void laConservazioneToglieSoloSegmentiAncoratiVecchiEIlRestoSiVerifica() throws Exception {
        eventi(5);
        ancora(T0);                                     // segmento 1: vecchio
        eventi(5);
        ancora(T0.plus(Duration.ofDays(20)));           // segmento 2: recente
        eventi(2);                                      // non ancorati
        String allarme = "INSERT INTO alarms(alarm_id, attacker_ip) VALUES (gen_random_uuid(), '%s')";
        db.sql(allarme.formatted("vecchio")).update();
        db.sql(allarme.formatted("a-cavallo")).update();
        db.sql("UPDATE events SET alarm_id = (SELECT alarm_id FROM alarms WHERE attacker_ip = 'vecchio') WHERE seq <= " + seq(2)).update();
        db.sql("UPDATE events SET alarm_id = (SELECT alarm_id FROM alarms WHERE attacker_ip = 'a-cavallo') WHERE seq IN (" + seq(3) + "," + seq(7) + ")").update();
        db.sql("INSERT INTO sessions(session_id, trap_id, source_ip, state_, started_at) VALUES ('orfana', 'web-01', '10.0.0.1', 'x', now())").update();

        conserva(Duration.ofDays(30), T0.plus(Duration.ofDays(29)));
        assertEquals(12L, db.sql("SELECT count(*) FROM events").query(Long.class).single());

        conserva(Duration.ofDays(30), T0.plus(Duration.ofDays(31)));
        assertEquals(7L, db.sql("SELECT count(*) FROM events").query(Long.class).single());
        assertEquals(List.of(), problemi());
        assertEquals(List.of("a-cavallo"), db.sql("SELECT attacker_ip FROM alarms").query(String.class).list());
        assertEquals(0L, db.sql("SELECT count(*) FROM sessions").query(Long.class).single());

        eventi(3);
        ancora(T0.plus(Duration.ofDays(31)));
        assertEquals(List.of(), problemi());
        // dopo la conservazione le manomissioni si scoprono ancora, anche quella che la imita
        long primo = seq(0);
        db.sql("DELETE FROM events WHERE seq = " + primo).update();
        assertTrue(!problemi().isEmpty());
    }

    @Test
    void laConservazioneNonSvuotaMaiIlDatabaseESpentaNonFaNulla() throws Exception {
        eventi(5);
        ancora(T0);
        conserva(Duration.ZERO, T0.plus(Duration.ofDays(9999)));
        assertEquals(5L, db.sql("SELECT count(*) FROM events").query(Long.class).single());
        // l'ultimo evento serve a continuare la catena: il suo segmento resta
        conserva(Duration.ofDays(1), T0.plus(Duration.ofDays(9999)));
        assertEquals(5L, db.sql("SELECT count(*) FROM events").query(Long.class).single());
        eventi(1);
        conserva(Duration.ofDays(1), T0.plus(Duration.ofDays(9999)));
        assertEquals(1L, db.sql("SELECT count(*) FROM events").query(Long.class).single());
        assertEquals(List.of(), problemi());
    }

    @Test
    void senzaCartellaDelleAncoreIlCollettoreFunzionaMaNonCancella() {
        eventi(2);
        anchors = new AnchorFile(dir.resolve("non-esiste").toString());
        ancora(T0);
        eventi(1);
        conserva(Duration.ofDays(1), T0.plus(Duration.ofDays(9999)));
        assertEquals(3L, db.sql("SELECT count(*) FROM events").query(Long.class).single());
    }
}
