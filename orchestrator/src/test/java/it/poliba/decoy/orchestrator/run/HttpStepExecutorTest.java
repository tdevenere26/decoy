package it.poliba.decoy.orchestrator.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import it.poliba.decoy.orchestrator.chain.Step;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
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

        server.start();
        executor = new HttpStepExecutor();
    }

    @AfterEach
    void stop() {
        executor.close();
        server.stop(0);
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

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }
}
