package it.poliba.decoy.webpanel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/**
 * Il pannello vero (Spring Boot) contro un PostgreSQL 17 vero, inizializzato con gli STESSI script
 * del database esca (traps/db/initdb). Le richieste HTTP sono quelle che farebbe un attaccante.
 * Serve Docker acceso.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WebPanelIntegrationTest {

    static final String PANEL_PW = "panel-test-pw";
    static final String HT01_PW = "ht01-test-pw";
    static final String HT02_PW = "ht02-test-pw";
    static final String HT03_PW = "ht03-test-pw";
    static final String HT04_PW = "ht04-test-pw";

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("gestionale")
            .withUsername("postgres")
            .withPassword("superuser-test-pw")
            .withEnv("PANEL_DB_PASSWORD", PANEL_PW)
            .withEnv("HT01_DB_PASSWORD", HT01_PW)
            .withEnv("HT02_CI_DB_PASSWORD", HT02_PW)
            .withEnv("HT03_SSH_DB_PASSWORD", HT03_PW)
            .withCopyFileToContainer(MountableFile.forHostPath("../db/initdb/01-schema.sql"),
                    "/docker-entrypoint-initdb.d/01-schema.sql")
            .withCopyFileToContainer(MountableFile.forHostPath("../db/initdb/02-ruoli.sh", 0755),
                    "/docker-entrypoint-initdb.d/02-ruoli.sh");

    @TempDir static Path tmp;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws Exception {
        Path docs = tmp.resolve("srv/documenti");
        Files.createDirectories(docs);
        Files.writeString(docs.resolve("listino-2026.txt"), "Listino prezzi 2026 (bozza)\n");
        // file FUORI dalla cartella documenti: il path traversal deve poterlo leggere
        Files.writeString(tmp.resolve("srv/fuori.txt"), "CONTENUTO-FUORI-CARTELLA\n");
        // cartella che il path traversal NON deve poter leggere (nel container: /proc, /sys, /app)
        Files.createDirectories(tmp.resolve("srv/riservato"));
        Files.writeString(tmp.resolve("srv/riservato/segreto.txt"), "NON-DEVE-USCIRE\n");
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", () -> "panel_app");
        r.add("spring.datasource.password", () -> PANEL_PW);
        r.add("decoy.documents-dir", docs::toString);
        r.add("decoy.events-file", () -> tmp.resolve("log/events.jsonl").toString());
        r.add("decoy.heartbeat-delay", () -> "PT1H"); // i test contano le righe: niente segnali di vita
        r.add("decoy.ht01-password", () -> HT01_PW);
        r.add("decoy.ht04-password", () -> HT04_PW);
        r.add("decoy.blocked-paths", () -> tmp.resolve("srv/riservato").toString());
    }

    @Value("${local.server.port}") int port;

    private HttpClient http;

    @BeforeEach
    void client() {
        http = HttpClient.newBuilder().cookieHandler(new CookieManager())
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5)).build();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> login(String user, String pw) throws Exception {
        String form = "username=" + enc(user) + "&password=" + enc(pw);
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> search(String q) throws Exception {
        return get("/clienti?q=" + enc(q));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private List<String> events() throws Exception {
        Path f = tmp.resolve("log/events.jsonl");
        return Files.exists(f) ? Files.readAllLines(f) : List.of();
    }

    private void loginAsAdmin() throws Exception {
        assertEquals(302, login("admin", "Gestionale!2024").statusCode());
    }

    @Test
    void loginPageIsPublicButOtherPagesRedirectToLogin() throws Exception {
        assertEquals(200, get("/login").statusCode());
        HttpResponse<String> r = get("/clienti");
        assertEquals(302, r.statusCode());
        assertTrue(r.headers().firstValue("Location").orElse("").endsWith("/login"));
        assertTrue(events().stream().anyMatch(e -> e.contains("\"web.access.denied\"")));
    }

    @Test
    void wrongPasswordIsRefusedAndLoggedWithoutThePassword() throws Exception {
        HttpResponse<String> r = login("admin", "tentativo-sbagliato-123");
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("Credenziali non valide"));
        String ev = events().stream().filter(e -> e.contains("\"web.login.failed\""))
                .reduce((a, b) -> b).orElseThrow();
        assertTrue(ev.contains("\"username\":\"admin\""), ev);
        assertFalse(ev.contains("tentativo-sbagliato-123"), "la password non va negli eventi");
    }

    /** Ultimo evento di login (riuscito o fallito). */
    private String lastLoginEvent() throws Exception {
        return events().stream().filter(e -> e.contains("\"web.login.")).reduce((a, b) -> b).orElseThrow();
    }

    @Test
    void loginInjectionInUsernameEntersWithoutPassword() throws Exception {
        assertEquals(302, login("admin' --", "x").statusCode(), "la SQL injection nel login deve funzionare davvero");
        assertEquals(200, get("/clienti").statusCode());
        String ev = lastLoginEvent();
        assertTrue(ev.contains("\"web.login.success\""), ev);
        assertTrue(ev.contains("\"username\":\"admin' --\""), "nell'evento c'è il testo digitato: " + ev);
        assertTrue(ev.contains("\"utente\":\"admin\""), ev);
        assertFalse(ev.contains("password_injection"), ev);
    }

    @Test
    void loginInjectionInPasswordIsFlaggedWithoutItsText() throws Exception {
        assertEquals(302, login("admin", "zzq' OR '1'='1").statusCode());
        String ev = lastLoginEvent();
        assertTrue(ev.contains("\"password_injection\":true"), ev);
        assertFalse(ev.contains("zzq"), "il testo della password non va negli eventi: " + ev);
    }

    @Test
    void apostropheInRealCredentialsIsNotAnAttack() throws Exception {
        HttpResponse<String> r = login("n.d'amico", "D'Amico26");
        assertEquals(200, r.statusCode());
        assertFalse(r.body().contains("PSQLException") || r.body().contains("syntax"), r.body());
        String ev = lastLoginEvent();
        assertTrue(ev.contains("\"web.login.failed\""), ev);
        assertFalse(ev.contains("password_injection") || ev.contains("D'Amico26"), ev);
    }

    @Test
    void stackedWritesThroughLoginAreBlocked() throws Exception {
        login("x'; UPDATE utenti_pannello SET password = 'hacked'; --", "x");
        login("x'; DELETE FROM utenti_pannello; --", "x");
        assertEquals(302, login("admin", "Gestionale!2024").statusCode());
    }

    @Test
    void panelPasswordsNeverReachTheDatabaseLog() throws Exception {
        login("admin", "segreto-nel-log-1");
        login("admin", "segreto-nel-log-2' errore");   // query sbagliata: PostgreSQL la scriverebbe nel log
        String log = DB.getLogs() + DB.execInContainer("sh", "-c",
                "cat \"$PGDATA\"/log/* 2>/dev/null; true").getStdout();
        assertFalse(log.contains("segreto-nel-log"), "password digitata nel log del database");
    }

    @Test
    void normalSearchWorksAndIsLogged() throws Exception {
        loginAsAdmin();
        HttpResponse<String> r = search("Ferramenta");
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("Ferramenta Lupo S.n.c."));
        assertTrue(events().stream().anyMatch(
                e -> e.contains("\"web.search\"") && e.contains("\"q\":\"Ferramenta\"")));
    }

    @Test
    void sqlInjectionUnionExtractsPanelPasswords() throws Exception {
        loginAsAdmin();
        String payload = "zzz' UNION SELECT 0, username, password, ruolo FROM utenti_pannello --";
        HttpResponse<String> r = search(payload);
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("Ventura1978"), "la SQL injection deve funzionare davvero");
        assertTrue(events().stream().anyMatch(e -> e.contains("UNION SELECT")),
                "il payload completo deve finire nell'evento");
    }

    @Test
    void stackedWritesAreBlockedByDatabasePrivileges() throws Exception {
        loginAsAdmin();
        // query impilate: la SQL injection prova a cancellare righe e la tabella
        search("x'; DELETE FROM clienti; --");
        search("x'; UPDATE utenti_pannello SET password = 'hacked'; --");
        search("x'; DROP TABLE clienti; --");
        assertTrue(search("Ferramenta").body().contains("Ferramenta Lupo S.n.c."),
                "le righe devono esserci ancora: il ruolo del pannello ha solo SELECT");
        assertEquals(302, login("admin", "Gestionale!2024").statusCode(),
                "la password di admin non deve essere cambiata");
    }

    @Autowired JdbcTemplate jdbc;

    @Test
    void largeObjectsCannotBeWrittenThroughSqlInjection() throws Exception {
        // I "large object" di PostgreSQL non dipendono dai permessi sulle tabelle: senza un REVOKE
        // esplicito, anche un ruolo che ha solo SELECT può scrivere dati sul disco del database
        // (la revisione indipendente ha creato 48 MB con una sola richiesta).
        loginAsAdmin();
        search("zzz' UNION SELECT lo_from_bytea(0, decode(repeat('ab', 1000), 'hex'))::int, '', '', '' --");
        search("zzz' UNION SELECT lo_create(0)::int, '', '', '' --");
        search("zzz' UNION SELECT lo_creat(-1)::int, '', '', '' --");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM pg_largeobject_metadata", Long.class),
                "la SQL injection non deve poter creare large object (scritture su disco)");
    }

    @Test
    void readingServerFilesThroughSqlIsBlocked() throws Exception {
        loginAsAdmin();
        HttpResponse<String> r = search(
                "zzz' UNION SELECT 0, pg_read_file('/etc/passwd'), '', '' --");
        assertFalse(r.body().contains("root:x:0:0"), "pg_read_file non deve essere permesso");
    }

    @Test
    void slowInjectedQueryIsCutByTimeout() throws Exception {
        loginAsAdmin();
        long t0 = System.nanoTime();
        HttpResponse<String> r = search("x' AND (SELECT 1 FROM pg_sleep(30)) IS NOT NULL --");
        long s = (System.nanoTime() - t0) / 1_000_000_000L;
        assertEquals(200, r.statusCode());
        // se la query lenta non partisse proprio, il test passerebbe in 0 s senza provare niente
        assertTrue(s >= 4, "la query lenta doveva partire e durare ~5 s, invece " + s + " s");
        assertTrue(s < 12, "la query lenta doveva essere interrotta dopo 5 s, invece " + s + " s");
    }

    @Test
    void pathTraversalReadsFilesOutsideTheDocumentsFolder() throws Exception {
        loginAsAdmin();
        HttpResponse<String> ok = get("/documenti/scarica?nome=" + enc("listino-2026.txt"));
        assertEquals(200, ok.statusCode());
        HttpResponse<String> r = get("/documenti/scarica?nome=" + enc("../fuori.txt"));
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("CONTENUTO-FUORI-CARTELLA"), "il path traversal deve funzionare");
        assertTrue(events().stream().anyMatch(
                e -> e.contains("\"web.download\"") && e.contains("../fuori.txt")));
    }

    @Test
    void missingDocumentGives404AndIsLogged() throws Exception {
        loginAsAdmin();
        assertEquals(404, get("/documenti/scarica?nome=" + enc("non-esiste.pdf")).statusCode());
        assertTrue(events().stream().anyMatch(
                e -> e.contains("\"web.download\"") && e.contains("\"found\":false")));
    }

    @Test
    void ht01DocumentIsCreatedAtStartupAndListed() throws Exception {
        loginAsAdmin();
        HttpResponse<String> list = get("/documenti");
        assertTrue(list.body().contains(DocumentSeeder.HT01_FILE), list.body());
        String doc = get("/documenti/scarica?nome=" + enc(DocumentSeeder.HT01_FILE)).body();
        assertTrue(doc.contains(HT01_PW));
        assertTrue(doc.contains("db-prod.internal"));
    }

    @Test
    void ht04DocumentWithSshAccountIsCreatedAtStartupAndListed() throws Exception {
        loginAsAdmin();
        assertTrue(get("/documenti").body().contains(DocumentSeeder.HT04_FILE));
        String doc = get("/documenti/scarica?nome=" + enc(DocumentSeeder.HT04_FILE)).body();
        assertTrue(doc.contains(HT04_PW), doc);
        assertTrue(doc.contains("svc-backup"), doc);
        assertTrue(doc.contains("srv-backup-01"), doc);
    }

    @Test
    void logoutEndsTheSession() throws Exception {
        loginAsAdmin();
        assertEquals(200, get("/clienti").statusCode());
        get("/logout");
        assertEquals(302, get("/clienti").statusCode());
    }

    @Test
    void errorsDoNotRevealTheFramework() throws Exception {
        loginAsAdmin();
        HttpResponse<String> r = search("'");
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("Errore nella ricerca"));
        assertFalse(r.body().contains("PSQLException") || r.body().contains("org.springframework"),
                "nessun dettaglio tecnico nella pagina");
        HttpResponse<String> nf = get("/pagina-che-non-esiste");
        assertFalse(nf.body().contains("Whitelabel"), nf.body());
    }

    @Test
    void timeoutCannotBeSwitchedOffByAnInjectedSet() throws Exception {
        // statement_timeout del ruolo è solo un valore predefinito di sessione: la SQL injection
        // impilata può azzerarlo. Il limite deve valere comunque (timeout lato pannello).
        loginAsAdmin();
        long t0 = System.nanoTime();
        search("x'; SET statement_timeout = 0; SELECT 0 AS id, '' AS ragione_sociale, '' AS citta, "
                + "'' AS email FROM pg_sleep(30); --");
        long s = (System.nanoTime() - t0) / 1_000_000_000L;
        assertTrue(s >= 4, "la query lenta doveva partire e durare ~5 s, invece " + s + " s");
        assertTrue(s < 12, "la query lenta doveva fermarsi dopo ~5 s anche con SET, invece " + s + " s");
    }

    @Test
    void panelRoleCannotCreateTemporaryTables() throws Exception {
        // anche le tabelle temporanee sono scritture su disco
        assertFalse(jdbc.queryForObject(
                "SELECT has_database_privilege(current_user, current_database(), 'TEMP')", Boolean.class),
                "panel_app non deve poter creare tabelle temporanee");
    }

    @Test
    void panelRoleCannotConnectToOtherDatabases() {
        String other = DB.getJdbcUrl().replaceAll("/gestionale(\\?|$)", "/postgres$1");
        assertThrows(SQLException.class,
                () -> DriverManager.getConnection(other, "panel_app", PANEL_PW).close(),
                "panel_app deve poter entrare solo nel database gestionale");
    }

    @Test
    void unknownPagesGiveHtmlNotSpringJsonAndAreLogged() throws Exception {
        loginAsAdmin();
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/backup/admin.php"))
                .header("Accept", "application/json").build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(404, r.statusCode());
        assertFalse(r.body().contains("\"timestamp\""), "il JSON d'errore di Spring rivela il framework: " + r.body());
        assertTrue(events().stream().anyMatch(e -> e.contains("web.page.notfound") && e.contains("/backup/admin.php")),
                "una pagina inesistente cercata da chi è entrato deve lasciare un evento");
    }

    // --- terza revisione -------------------------------------------------------------------

    private HttpResponse<String> getAs(String path, String userAgent) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("User-Agent", userAgent).timeout(Duration.ofSeconds(20)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private String lastEvent(String type) throws Exception {
        return events().stream().filter(e -> e.contains("\"" + type + "\""))
                .reduce((a, b) -> b).orElseThrow(() -> new AssertionError("nessun evento " + type));
    }

    @Test
    void backupRoleCannotOpenMoreThanThreeConnections() throws Exception {
        // Con HT-01 l'attaccante usa psql: può azzerare statement_timeout con un SET, quindi il
        // danno lo limita il numero di connessioni (più CPU/RAM del container nel compose).
        List<java.sql.Connection> open = new java.util.ArrayList<>();
        try {
            for (int i = 0; i < 3; i++) {
                open.add(DriverManager.getConnection(DB.getJdbcUrl(), "backup", HT01_PW));
            }
            SQLException e = assertThrows(SQLException.class,
                    () -> DriverManager.getConnection(DB.getJdbcUrl(), "backup", HT01_PW).close(),
                    "la quarta connessione di backup deve essere rifiutata");
            assertTrue(e.getMessage().contains("too many connections for role"), e.getMessage());
        } finally {
            for (java.sql.Connection c : open) {
                c.close();
            }
        }
    }

    @Test
    void panelRoleHasAConnectionLimit() {
        assertEquals(12, jdbc.queryForObject(
                "SELECT rolconnlimit FROM pg_roles WHERE rolname = 'panel_app'", Integer.class));
    }

    @Test
    void pathTraversalCannotReadTheEventsFile() throws Exception {
        // leggere i propri eventi rivelerebbe che il pannello è un'esca
        loginAsAdmin();
        HttpResponse<String> r = get("/documenti/scarica?nome=" + enc("../../log/events.jsonl"));
        assertEquals(404, r.statusCode());
        assertFalse(r.body().contains("web.login.success"), r.body());
        String ev = lastEvent("web.download");
        assertTrue(ev.contains("../../log/events.jsonl") && ev.contains("\"blocked\":true"), ev);
    }

    @Test
    void pathTraversalCannotReadBlockedFolders() throws Exception {
        // nel container: /proc (variabili d'ambiente), /sys, /app (il jar del pannello)
        loginAsAdmin();
        HttpResponse<String> r = get("/documenti/scarica?nome=" + enc("../riservato/segreto.txt"));
        assertEquals(404, r.statusCode());
        assertFalse(r.body().contains("NON-DEVE-USCIRE"));
        String ev = lastEvent("web.download");
        assertTrue(ev.contains("riservato/segreto.txt") && ev.contains("\"blocked\":true"), ev);
        // il path traversal verso il resto del sistema funziona ancora
        assertEquals(200, get("/documenti/scarica?nome=" + enc("../fuori.txt")).statusCode());
    }

    @Test
    void deniedRequestsKeepQueryAndUserAgent() throws Exception {
        // uno scanner che attacca senza login deve lasciare il payload e la sua "firma"
        HttpResponse<String> r = getAs("/clienti?q=" + enc("' UNION SELECT 1 --"), "sqlmap/1.9");
        assertEquals(302, r.statusCode());
        String ev = lastEvent("web.access.denied");
        // la query è registrata così come è arrivata (codificata nell'URL)
        assertTrue(ev.contains("UNION+SELECT+1"), ev);
        assertTrue(ev.contains("\"user_agent\":\"sqlmap/1.9\""), ev);
    }

    @Test
    void notFoundEventsKeepQueryAndUserAgent() throws Exception {
        loginAsAdmin();
        getAs("/phpmyadmin/index.php?db=" + enc("gestionale"), "Nikto/2.5");
        String ev = lastEvent("web.page.notfound");
        assertTrue(ev.contains("/phpmyadmin/index.php") && ev.contains("db=gestionale"), ev);
        assertTrue(ev.contains("\"user_agent\":\"Nikto/2.5\""), ev);
    }

    @Test
    void backupRoleCannotFillTheDiskWithTemporaryFiles() throws Exception {
        // Senza timeout (SET statement_timeout = 0) un ordinamento enorme scriverebbe file
        // temporanei senza fine. temp_file_limit lo può cambiare solo il superuser.
        try (java.sql.Connection c = DriverManager.getConnection(DB.getJdbcUrl(), "backup", HT01_PW);
                java.sql.Statement st = c.createStatement()) {
            st.execute("SET statement_timeout = 0");
            SQLException e = assertThrows(SQLException.class, () -> st.executeQuery(
                    "SELECT g FROM generate_series(1, 50000000) g ORDER BY g DESC LIMIT 1"));
            assertTrue(e.getMessage().contains("temporary file size exceeds"), e.getMessage());
            assertThrows(SQLException.class, () -> st.execute("SET temp_file_limit = -1"),
                    "backup non deve poter togliere il limite");
        }
    }

    @Test
    void nullByteTraversalIsAnsweredAndLogged() throws Exception {
        // classico payload da path traversal: "../../etc/passwd%00.pdf". Java rifiuta il carattere
        // NUL nei percorsi: deve diventare un 404 con evento, non un 500 senza traccia.
        loginAsAdmin();
        HttpResponse<String> r = get("/documenti/scarica?nome=" + enc("../../etc/passwd\u0000.pdf"));
        assertEquals(404, r.statusCode());
        String ev = lastEvent("web.download");
        assertTrue(ev.contains("etc/passwd") && ev.contains("InvalidPathException"), ev);
    }

    // --- blocco 2b: il ruolo dell'honeytoken HT-02 (segreto della pipeline CI in Gitea) -------

    @Test
    void ciDeployRoleReadsOrdersButNothingElseAndCannotWrite() throws Exception {
        try (java.sql.Connection c = DriverManager.getConnection(DB.getJdbcUrl(), "ci_deploy", HT02_PW);
                java.sql.Statement st = c.createStatement()) {
            try (java.sql.ResultSet rs = st.executeQuery("SELECT count(*) FROM ordini")) {
                assertTrue(rs.next() && rs.getLong(1) > 0, "ci_deploy deve leggere gli ordini");
            }
            for (String sql : List.of("SELECT * FROM clienti", "SELECT * FROM utenti_pannello",
                    "DELETE FROM ordini", "INSERT INTO ordini DEFAULT VALUES",
                    "CREATE TABLE x (i int)")) {
                SQLException e = assertThrows(SQLException.class, () -> st.execute(sql), sql);
                assertEquals("42501", e.getSQLState(), sql + ": " + e.getMessage()); // permesso negato
            }
        }
    }

    @Test
    void ciDeployRoleHasTheSameLimitsAsBackup() {
        assertEquals(3, jdbc.queryForObject(
                "SELECT rolconnlimit FROM pg_roles WHERE rolname = 'ci_deploy'", Integer.class));
        String cfg = String.join(",", jdbc.queryForList(
                "SELECT unnest(setconfig) FROM pg_db_role_setting s JOIN pg_roles r ON r.oid = s.setrole"
                        + " WHERE r.rolname = 'ci_deploy'", String.class));
        assertTrue(cfg.contains("temp_file_limit=100MB") && cfg.contains("log_statement=all")
                && cfg.contains("statement_timeout=30s"), cfg);
    }
}
