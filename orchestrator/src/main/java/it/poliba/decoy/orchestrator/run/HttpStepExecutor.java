package it.poliba.decoy.orchestrator.run;

import it.poliba.decoy.orchestrator.chain.Step;
import it.poliba.decoy.orchestrator.chain.Template;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Esegue una richiesta HTTP al pannello web con il client di Java 21 (java.net.http).
 *
 * <p>Un solo client per tutta la catena: il {@link CookieManager} tiene il cookie di sessione, così
 * l'attaccante entra una volta e gli step dopo restano autenticati. I redirect NON vengono seguiti:
 * seguirne uno verso un altro host aggirerebbe allowed_targets, e comunque per il pannello il 302 del
 * login è di per sé il segnale di "riuscito" (una password sbagliata resta 200).
 */
final class HttpStepExecutor {

    private static final Logger LOG = LoggerFactory.getLogger(HttpStepExecutor.class);

    private final HttpClient client = HttpClient.newBuilder()
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    String execute(Step.Http step, Map<String, String> values) throws StepFailedException {
        Target t = Target.parse(step.target());
        String url = "http://" + t.host() + ":" + t.port() + Template.render(step.path(), values)
                + queryString(step.query(), values);
        LOG.info("[{}] {} {}", step.id(), step.method(), url);

        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(step.timeoutSeconds()));
        if (step.method().equals("POST")) {
            b.header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(formBody(step.form(), values)));
        } else {
            b.GET();
        }

        HttpResponse<String> response;
        try {
            response = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException ex) {
            String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            throw new StepFailedException("HTTP non riuscito: " + msg, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new StepFailedException("HTTP interrotto", ex);
        }
        if (response.statusCode() != step.expectedStatus()) {
            throw new StepFailedException("atteso stato HTTP " + step.expectedStatus()
                    + ", ricevuto " + response.statusCode());
        }
        return response.body();
    }

    private static String queryString(Map<String, String> query, Map<String, String> values) {
        if (query.isEmpty()) {
            return "";
        }
        return "?" + encodePairs(query, values);
    }

    private static String formBody(Map<String, String> form, Map<String, String> values) {
        return encodePairs(form, values);
    }

    /** nome=valore&nome=valore, con nome e valore codificati per l'URL e le ${variabili} sostituite. */
    private static String encodePairs(Map<String, String> pairs, Map<String, String> values) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String> e : pairs.entrySet()) {
            parts.add(enc(e.getKey()) + "=" + enc(Template.render(e.getValue(), values)));
        }
        return String.join("&", parts);
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    void close() {
        client.close();
    }
}
