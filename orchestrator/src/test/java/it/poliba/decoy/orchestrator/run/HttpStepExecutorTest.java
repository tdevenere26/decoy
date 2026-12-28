package it.poliba.decoy.orchestrator.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import it.poliba.decoy.orchestrator.LogCapture;
import it.poliba.decoy.orchestrator.chain.Step;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Lo step HTTP contro un server finto (com.sun.net.httpserver) su localhost: niente Docker.
 * Il server imita il pannello: {@code POST /login} riuscito risponde 302 e mette un cookie di
 * sessione; {@code GET /aperta} risponde in modo diverso a seconda che il cookie ci sia.
 */
class HttpStepExecutorTest {

    private HttpServer server;
    private HttpStepExecutor executor;
    private ExecutorService serverThreads;
    private final CountDownLatch clientClosed = new CountDownLatch(1);

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        // Login: con le credenziali giuste risponde 302 e piazza il cookie di sessione.
        server.createContext("/login", ex -> {
            Map<String, String> form = parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if ("admin".equals(form.get("username")) && "segreta".equals(form.get("password"))) {
                ex.getResponseHeaders().add("Set-Cookie", "sid=ok; Path=/");
                reply(ex, 302, "redirect");
            } else {
                reply(ex, 200, "login fallito"); // password sbagliata: resta 200, come il pannello vero
            }
        });

        // Pagina protetta: col cookie di sessione mostra il segreto, senza no.
        server.createContext("/aperta", ex -> {
            String cookie = header(ex, "Cookie");
            if (cookie != null && cookie.contains("sid=ok")) {
                reply(ex, 200, "dentro: SEGRETO=abc123\n");
            } else {
                reply(ex, 200, "fuori\n");
            }
        });

        // Risponde 302 verso un ALTRO host: con Redirect.NEVER non deve essere seguito.
        server.createContext("/redirect", ex -> {
            ex.getResponseHeaders().add("Location", "http://altro.host.invalid/");
            reply(ex, 302, "NON-SEGUITO");
        });

        // Più lento del timeout dello step.
        server.createContext("/lento", ex -> {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            reply(ex, 200, "tardi");
        });

        // Intestazioni subito, poi un byte ogni 100 ms per 20 s: più lento del timeout dello step.
        server.createContext("/goccia", ex -> {
            ex.sendResponseHeaders(200, 0);
            for (int i = 0; i < 200; i++) {
                ex.getResponseBody().write('x');
                ex.getResponseBody().flush();
                pause(100);
            }
            ex.close();
        });

        // Corpo senza fine: 64 KiB ogni 20 ms (circa 3 MiB al secondo) finché il client non chiude.
        server.createContext("/infinito", ex -> {
            ex.sendResponseHeaders(200, 0);
            byte[] block = new byte[64 * 1024];
            try {
                while (true) {
                    ex.getResponseBody().write(block);
                    ex.getResponseBody().flush();
                    pause(20);
                }
            } catch (IOException closed) {
                clientClosed.countDown();
            }
        });

        // /grande?N: un corpo di N byte.
        server.createContext("/grande", ex ->
                reply(ex, 200, "x".repeat(Integer.parseInt(ex.getRequestURI().getQuery().replace("n=", "")))));


        // Il percorso così come è arrivato, senza decodificarlo.
        server.createContext("/eco/", ex -> reply(ex, 200, ex.getRequestURI().toString()));

        serverThreads = Executors.newCachedThreadPool();
        server.setExecutor(serverThreads); // un esercizio lento non blocca gli altri
        server.start();
        executor = new HttpStepExecutor();
    }

    @AfterEach
    void stop() {
        executor.close();
        server.stop(0);
        serverThreads.shutdownNow();
    }

    private String target() {
        return "127.0.0.1:" + server.getAddress().getPort();
    }

    private Step.Http http(String id, String method, String path, Map<String, String> form, int expectedStatus,
            int timeoutSeconds) {
        return new Step.Http(id, "http", target(), method, path, Map.of(), form, expectedStatus, timeoutSeconds, Map.of());
    }

    @Test
    void ilCookieDiSessioneRestaTraUnoStepELAltro() throws Exception {
        // 1. login: 302 e cookie messo nel CookieManager dell'executor
        String login = executor.execute(
                http("login", "POST", "/login", Map.of("username", "admin", "password", "segreta"), 302, 10), Map.of());
        assertEquals("redirect", login);

        // 2. pagina protetta: stesso executor, quindi il cookie viene rimandato e si entra
        String dentro = executor.execute(http("apri", "GET", "/aperta", Map.of(), 200, 10), Map.of());
        assertTrue(dentro.contains("SEGRETO=abc123"), () -> "il cookie non è stato riusato: " + dentro);
    }

    @Test
    void unoStatoHttpInattesoFaFallireLoStep() {
        StepFailedException ex = assertThrows(StepFailedException.class,
                () -> executor.execute(http("apri", "GET", "/aperta", Map.of(), 404, 10), Map.of()));

        assertEquals("atteso stato HTTP 404, ricevuto 200", ex.getMessage());
    }

    @Test
    void unRedirectVersoUnAltroHostNonVieneSeguito() throws Exception {
        // atteso 302: se il client seguisse il redirect vedremmo un altro stato (o un errore di rete
        // verso altro.host.invalid). Invece torna il 302 col corpo del nostro server.
        String body = executor.execute(http("salta", "GET", "/redirect", Map.of(), 302, 10), Map.of());

        assertEquals("NON-SEGUITO", body);
    }

    @Test
    void unaRispostaPiuLentaDelTimeoutEUnFallimento() {
        StepFailedException ex = assertThrows(StepFailedException.class,
                () -> executor.execute(http("lento", "GET", "/lento", Map.of(), 200, 1), Map.of()));

        assertTrue(ex.getMessage().startsWith("HTTP non riuscito"), ex.getMessage());
    }

    @Test
    void unCorpoPiuLentoDelTimeoutEUnFallimentoEntroLaScadenza() {
        StepFailedException ex = assertTimeoutPreemptively(Duration.ofSeconds(4), () ->
                assertThrows(StepFailedException.class,
                        () -> executor.execute(http("goccia", "GET", "/goccia", Map.of(), 200, 1), Map.of())));

        assertEquals("HTTP non riuscito: tempo scaduto (1 s)", ex.getMessage());
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> executor.close(), "close() non deve aspettare il server");
    }

    @Test
    void unCorpoSenzaFineSiFermaAlLimiteEChiudeLaConnessione() {
        StepFailedException ex = assertTimeoutPreemptively(Duration.ofSeconds(8), () ->
                assertThrows(StepFailedException.class,
                        () -> executor.execute(http("infinito", "GET", "/infinito", Map.of(), 200, 6), Map.of())));

        assertEquals("HTTP non riuscito: corpo della risposta oltre 1048576 byte", ex.getMessage());
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> assertTrue(clientClosed.await(3, TimeUnit.SECONDS)),
                "la connessione deve essere chiusa: il server se ne accorge scrivendo");
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> executor.close());
    }

    @Test
    void unCorpoDiEsattamenteUnMebibyteEAccettato() throws Exception {
        String body = executor.execute(get("/grande", Map.of("n", "1048576")), Map.of());

        assertEquals(1048576, body.length());
    }

    @Test
    void unByteOltreIlLimiteFaFallireLoStep() {
        StepFailedException ex = assertThrows(StepFailedException.class,
                () -> executor.execute(get("/grande", Map.of("n", "1048577")), Map.of()));

        assertEquals("HTTP non riuscito: corpo della risposta oltre 1048576 byte", ex.getMessage());
    }

    @Test
    void leVariabiliNelPercorsoSonoCodificate() throws Exception {
        String body = executor.execute(get("/eco/${nome}/fine", Map.of()), Map.of("nome", "a b/è?c=1#d%"));

        assertEquals("/eco/a%20b%2F%C3%A8%3Fc%3D1%23d%25/fine", body);
    }

    @Test
    void neiLogRestanoINomiDelleVariabiliNonIValori() throws Exception {
        try (LogCapture log = new LogCapture()) {
            executor.execute(get("/eco/${nome}", Map.of("q", "${segreto}")),
                    Map.of("nome", "percorso-riservato", "segreto", "Valore-1"));

            assertTrue(log.text().contains("/eco/${nome}?q=${segreto}"), log.text());
            assertFalse(log.text().contains("percorso-riservato"), log.text());
            assertFalse(log.text().contains("Valore-1"), log.text());
        }
    }

    private Step.Http get(String path, Map<String, String> query) {
        return new Step.Http("g", "http", target(), "GET", path, query, Map.of(), 200, 10, Map.of());
    }

    // --- piccoli aiuti per il server finto ---

    private static String header(HttpExchange ex, String name) {
        List<String> v = ex.getRequestHeaders().get(name);
        return v == null || v.isEmpty() ? null : v.get(0);
    }

    private static Map<String, String> parse(String body) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        if (body.isBlank()) {
            return out;
        }
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            if (eq >= 0) {
                out.put(java.net.URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }
}
