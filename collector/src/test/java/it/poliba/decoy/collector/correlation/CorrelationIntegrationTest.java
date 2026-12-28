package it.poliba.decoy.collector.correlation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/**
 * Regole della correlazione su un PostgreSQL vero (stesso 01_schema.sql del laboratorio), con
 * eventi scritti direttamente nel database e orari decisi dal test.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class CorrelationIntegrationTest {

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
        r.add("decoy.correlation.enabled", () -> false); // la chiama il test, con l'ora che vuole
    }

    static final Instant T0 = Instant.parse("2026-12-23T10:00:00Z");
    static final String ATT = "172.20.0.6";       // attaccante
    static final String ESCA_SSH = "172.20.0.3";  // indirizzo dell'esca SSH sulla rete delle esche

    @Autowired JdbcClient db;
    @Autowired CorrelationService correlation;

    @BeforeEach
    void pulisci() {
        db.sql("UPDATE events SET alarm_id = NULL").update();
        db.sql("DELETE FROM alarms").update();
        db.sql("DELETE FROM events").update();
        db.sql("DELETE FROM sessions").update();
    }

    private UUID ev(int second, String trap, String type, String ip, String session, String ht) {
        UUID id = UUID.randomUUID();
        Timestamp ts = Timestamp.from(T0.plusSeconds(second));
        if (session != null) {
            db.sql("INSERT INTO sessions(session_id, trap_id, source_ip, state_, started_at) VALUES (?, ?, ?, 'connessione', ?) ON CONFLICT DO NOTHING")
                    .params(session, trap, ip, ts).update();
        }
        db.sql("INSERT INTO events(event_id, timestamp_, trap_id, trap_type, event_type, source_ip, session_id, honeytoken_id, details) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, '{}')")
                .params(id, ts, trap, trap.substring(0, trap.indexOf('-')), type, ip, session, ht).update();
        return id;
    }

    private UUID ev(int second, String trap, String type, String ip) {
        return ev(second, trap, type, ip, null, null);
    }

    /** Correlazione eseguita "dopo" tutti gli eventi del test (oltre l'attesa di 10 s). */
    private void correlateAll() {
        correlation.correlate(T0.plusSeconds(100_000));
    }

    private long alarms() {
        return db.sql("SELECT count(*) FROM alarms").query(Long.class).single();
    }

    private UUID alarmOf(UUID event) {
        return db.sql("SELECT alarm_id FROM events WHERE event_id = ?").param(event).query(UUID.class).single();
    }

    private List<String> pathOf(UUID alarm) {
        return db.sql("SELECT e->>'trap_id' || ':' || (e->>'event_type') FROM alarms, jsonb_array_elements(path_) e WHERE alarm_id = ?")
                .param(alarm).query(String.class).list();
    }

    @Test
    void catenaWebPoiHoneytokenNelDatabaseUnSoloAllarmeConIlPercorso() {
        UUID login = ev(0, "web-01", "login_attempt", ATT);
        ev(5, "web-01", "login_success", ATT);
        ev(10, "web-01", "sql_injection", ATT);
        ev(20, "web-01", "page_view", ATT);              // scarica accesso-db-backup.txt
        UUID ht = ev(60, "db-01", "honeytoken_used", ATT, null, "HT-01");
        correlateAll();
        assertEquals(1, alarms());
        UUID a = alarmOf(ht);
        assertEquals(a, alarmOf(login));
        assertEquals(List.of("web-01:login_attempt", "web-01:login_success", "web-01:sql_injection",
                "web-01:page_view", "db-01:honeytoken_used"), pathOf(a));
        assertEquals("[\"web-01\", \"db-01\"]", db.sql("SELECT traps::text FROM alarms").query(String.class).single());
        assertEquals("sql_injection", db.sql("SELECT opened_by FROM alarms").query(String.class).single());
        assertEquals(ATT, db.sql("SELECT attacker_ip FROM alarms").query(String.class).single());
    }

    @Test
    void pivotDallEscaSshConHt03NonDipendeDallIp() {
        // l'attaccante entra in SSH (niente di "d'attacco" da solo), legge backup.conf e usa HT-03
        // DALL'esca: il database vede l'IP dell'esca, non quello dell'attaccante
        UUID login = ev(0, "ssh-01", "login_success", ATT, "ssh-c1", null);
        ev(1, "ssh-01", "ssh_session_state", ATT, "ssh-c1", null);
        UUID ht = ev(40, "db-01", "honeytoken_used", ESCA_SSH, "db-x1", "HT-03");
        UUID close = ev(90, "ssh-01", "ssh_session_state", ATT, "ssh-c1", null);
        correlateAll();
        assertEquals(1, alarms());
        UUID a = alarmOf(ht);
        assertEquals(a, alarmOf(login));
        assertEquals(a, alarmOf(close));
        assertEquals(ATT, db.sql("SELECT attacker_ip FROM alarms").query(String.class).single());
        assertEquals("[\"ssh-01\", \"db-01\"]", db.sql("SELECT traps::text FROM alarms").query(String.class).single());
    }

    @Test
    void dueCateneDalloStessoIpSeparateDaUnaPausaNonSiMescolano() {
        UUID first = ev(0, "web-01", "sql_injection", ATT);
        UUID second = ev(15 * 60, "web-01", "path_traversal", ATT); // 15 minuti dopo: oltre i 10
        correlateAll();
        assertEquals(2, alarms());
        assertEquals(false, alarmOf(first).equals(alarmOf(second)));
    }

    @Test
    void dueAttaccantiContemporaneiNonSiMescolano() {
        UUID a = ev(0, "web-01", "sql_injection", ATT);
        UUID b = ev(1, "web-01", "sql_injection", "172.20.0.9");
        ev(2, "web-01", "page_view", ATT);
        correlateAll();
        assertEquals(2, alarms());
        assertEquals(2L, db.sql("SELECT count(*) FROM events WHERE alarm_id = ?").param(alarmOf(a)).query(Long.class).single());
        assertEquals(1L, db.sql("SELECT count(*) FROM events WHERE alarm_id = ?").param(alarmOf(b)).query(Long.class).single());
    }

    @Test
    void navigazioneNormaleNessunAllarme() {
        ev(0, "web-01", "login_success", "172.20.0.7");
        ev(5, "web-01", "page_view", "172.20.0.7");
        ev(9, "web-01", "page_view", "172.20.0.7");
        ev(12, "web-01", "logout", "172.20.0.7");
        ev(20, "git-01", "git_access", "172.20.0.7");
        correlateAll();
        assertEquals(0, alarms());
    }

    @Test
    void quattroLoginFallitiNoCinqueSi() {
        for (int i = 0; i < 4; i++) {
            ev(i * 10, "ssh-01", "login_attempt", ATT);
        }
        correlateAll();
        assertEquals(0, alarms());
        UUID fifth = ev(50, "ssh-01", "login_attempt", ATT);
        correlateAll();
        assertEquals(1, alarms());
        assertEquals(5L, db.sql("SELECT count(*) FROM events WHERE alarm_id = ?").param(alarmOf(fifth)).query(Long.class).single());
    }

    @Test
    void cinqueLoginFallitiTroppoDistanziatiNessunAllarme() {
        for (int i = 0; i < 5; i++) {
            ev(i * 40, "ssh-01", "login_attempt", ATT); // 5 in 160 secondi: oltre i 2 minuti
        }
        correlateAll();
        assertEquals(0, alarms());
    }

    @Test
    void eventiTroppoRecentiAspettanoLAttesa() {
        ev(0, "web-01", "sql_injection", ATT);
        assertEquals(0, correlation.correlate(T0.plusSeconds(5)));   // arrivato da 5 s: aspetta
        assertEquals(0, alarms());
        assertEquals(1, correlation.correlate(T0.plusSeconds(11)));  // dopo 10 s: esaminato
        assertEquals(1, alarms());
    }

    @Test
    void ripetereLaCorrelazioneNonCambiaNulla() {
        ev(0, "web-01", "sql_injection", ATT);
        ev(30, "db-01", "honeytoken_used", ATT, null, "HT-01");
        correlateAll();
        String before = db.sql("SELECT path_::text FROM alarms").query(String.class).single();
        assertEquals(0, correlation.correlate(T0.plusSeconds(200_000)));
        assertEquals(before, db.sql("SELECT path_::text FROM alarms").query(String.class).single());
        assertEquals(1, alarms());
    }

    // --- a chi si attribuisce l'uso di un honeytoken ---

    static final String X = "172.20.0.11";
    static final String Y = "172.20.0.12";
    static final String C = "172.20.0.13";

    /** Evento che ha letto il posto dove è nascosto ht: come lo salva il collettore. */
    private UUID lettura(int second, String trap, String type, String ip, String session, String ht, String technique) {
        UUID id = ev(second, trap, type, ip, session, null);
        db.sql("UPDATE events SET details = jsonb_build_object('honeytoken_read', ?::text), mitre_technique = ? WHERE event_id = ?")
                .params(ht, technique, id).update();
        return id;
    }

    private String attackerOf(UUID event) {
        return db.sql("SELECT attacker_ip FROM alarms WHERE alarm_id = ?").param(alarmOf(event)).query(String.class).single();
    }

    private boolean senzaAllarme(UUID event) {
        return db.sql("SELECT alarm_id IS NULL FROM events WHERE event_id = ?").param(event).query(Boolean.class).single();
    }

    @Test
    void lUsoVaAChiHaPrelevatoIlTokenNonAllUltimoVisitatore() {
        UUID preleva = lettura(0, "web-01", "page_view", X, null, "HT-01", "T1552.001");
        UUID login = ev(30, "web-01", "login_success", C);
        UUID naviga = ev(40, "web-01", "page_view", C);
        UUID uso = ev(60, "db-01", "honeytoken_used", Y, null, "HT-01");
        UUID dopo = ev(70, "web-01", "page_view", C);
        correlateAll();
        assertEquals(1, alarms());
        assertEquals(X, attackerOf(uso));
        assertEquals(alarmOf(preleva), alarmOf(uso));
        for (UUID e : List.of(login, naviga, dopo)) {
            assertEquals(true, senzaAllarme(e));
        }
    }

    @Test
    void traPiuLettoriPrimaLoStessoIpPoiIlPiuRecente() {
        lettura(0, "web-01", "page_view", Y, null, "HT-01", "T1552.001");
        lettura(10, "web-01", "page_view", X, null, "HT-01", "T1552.001");
        UUID diretto = ev(20, "db-01", "honeytoken_used", Y, null, "HT-01");
        UUID daAltrove = ev(30, "db-01", "honeytoken_used", "172.20.0.99", null, "HT-01");
        correlateAll();
        assertEquals(Y, attackerOf(diretto));
        assertEquals(X, attackerOf(daAltrove));
        assertEquals(2, alarms());
    }

    @Test
    void senzaLettureNoteEConPiuVisitatoriNessunoVieneIncolpato() {
        UUID a = ev(0, "ssh-01", "login_success", X, "ssh-x", null);
        UUID c = ev(10, "ssh-01", "login_success", C, "ssh-c", null);
        UUID uso = ev(40, "db-01", "honeytoken_used", ESCA_SSH, null, "HT-03");
        correlateAll();
        assertEquals(1, alarms());
        assertEquals(ESCA_SSH, attackerOf(uso));
        assertEquals(true, senzaAllarme(a));
        assertEquals(true, senzaAllarme(c));
    }

    @Test
    void senzaLettureNoteLoStessoIpEDirettoAncheConAltriVisitatori() {
        UUID a = ev(0, "ssh-01", "login_success", X, "ssh-x", null);
        UUID c = ev(10, "ssh-01", "login_success", C, "ssh-c", null);
        UUID uso = ev(40, "db-01", "honeytoken_used", X, null, "HT-03");
        correlateAll();
        assertEquals(1, alarms());
        assertEquals(X, attackerOf(uso));
        assertEquals(alarmOf(a), alarmOf(uso));
        assertEquals(true, senzaAllarme(c));
    }

    @Test
    void unaLetturaTroppoVecchiaNonConta() {
        lettura(0, "web-01", "page_view", X, null, "HT-01", "T1552.001");
        UUID uso = ev(11 * 60, "db-01", "honeytoken_used", Y, null, "HT-01");
        correlateAll();
        assertEquals(Y, attackerOf(uso));
        assertEquals(2, alarms());
    }

    @Test
    void laLetturaDiUnHoneytokenApreUnAllarmeIlCloneDaSoloNo() {
        UUID clone = lettura(0, "git-01", "git_access", C, null, "HT-02", "T1213.003");
        UUID login = ev(5, "web-01", "login_success", X);
        UUID doc = lettura(10, "web-01", "page_view", X, null, "HT-01", "T1552.001");
        correlateAll();
        assertEquals(1, alarms());
        assertEquals(alarmOf(login), alarmOf(doc));
        assertEquals("honeytoken_read", db.sql("SELECT opened_by FROM alarms").query(String.class).single());
        assertEquals(true, senzaAllarme(clone));
    }

    @Test
    void ancheIlCloneContaComeLetturaPerLUso() {
        lettura(0, "git-01", "git_access", X, null, "HT-02", "T1213.003");
        ev(10, "git-01", "page_view", C);
        UUID uso = ev(40, "db-01", "honeytoken_used", Y, null, "HT-02");
        correlateAll();
        assertEquals(1, alarms());
        assertEquals(X, attackerOf(uso));
    }

    /** HT-04: password SSH scritta in un documento del pannello; il suo uso è un login sull'esca SSH. */
    private void catalogaHt04() {
        db.sql("INSERT INTO honeytokens(honeytoken_id, type, placed_in) VALUES ('HT-04', 'credenziale', 'web-01:/documenti/note.txt') ON CONFLICT DO NOTHING").update();
    }

    @Test
    void ht04LettoSulWebEUsatoInSshConUnaSessioneGiaIniziata() {
        catalogaHt04();
        UUID doc = lettura(0, "web-01", "page_view", X, null, "HT-04", "T1552.001");
        UUID prima = ev(30, "ssh-01", "login_attempt", Y, "ssh-y", null);
        UUID uso = ev(32, "ssh-01", "honeytoken_used", Y, "ssh-y", "HT-04");
        UUID apre = ev(33, "ssh-01", "ssh_session_state", Y, "ssh-y", null);
        correlateAll();
        assertEquals(1, alarms());
        assertEquals(X, attackerOf(doc));
        for (UUID e : List.of(prima, uso, apre)) {
            assertEquals(alarmOf(doc), alarmOf(e));
        }
    }

    @Test
    void ht04ChiLoHaLettoVinceSullAllarmeCheLaSessioneHaGia() {
        catalogaHt04();
        UUID doc = lettura(0, "web-01", "page_view", X, null, "HT-04", "T1552.001");
        for (int i = 0; i < 5; i++) {
            ev(20 + i, "ssh-01", "login_attempt", Y, "ssh-y", null); // apre da sola un allarme di Y
        }
        UUID uso = ev(30, "ssh-01", "honeytoken_used", Y, "ssh-y", "HT-04");
        UUID apre = ev(31, "ssh-01", "ssh_session_state", Y, "ssh-y", null);
        correlateAll();
        assertEquals(alarmOf(doc), alarmOf(uso));
        assertEquals(alarmOf(doc), alarmOf(apre)); // il seguito della sessione resta con l'uso del token
        assertEquals(2, alarms());
    }
}
