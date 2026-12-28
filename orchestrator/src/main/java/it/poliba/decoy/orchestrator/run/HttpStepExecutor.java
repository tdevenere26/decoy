package it.poliba.decoy.orchestrator.run;

import it.poliba.decoy.orchestrator.chain.Step;
import it.poliba.decoy.orchestrator.chain.Template;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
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

    /** Le pagine delle esche sono di pochi KiB: 1 MiB basta e protegge la memoria del runner. */
    static final int MAX_BODY_BYTES = 1024 * 1024;

    private final HttpClient client = HttpClient.newBuilder()
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private final String userAgent;

    HttpStepExecutor() {
        this(null);
    }

    /** @param userAgent null = quello del client di Java */
    HttpStepExecutor(String userAgent) {
        this.userAgent = userAgent;
    }

    String execute(Step.Http step, Map<String, String> values) throws StepFailedException {
        Target t = Target.parse(step.target());
        String base = "http://" + t.host() + ":" + t.port();
        // nel percorso un valore è un segmento: "/", "?" o spazi al suo interno vanno codificati
        String url = base + Template.render(step.path(), values, Template::encodePathSegment)
                + queryString(step.query(), values);
        LOG.info("[{}] {} {}", step.id(), step.method(), base + step.path() + readableQuery(step.query()));

        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url));
        if (userAgent != null) {
            b.header("User-Agent", userAgent);
        }
        if (step.method().equals("POST")) {
            b.header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(formBody(step.form(), values)));
        } else {
            b.GET();
        }

        HttpResponse<String> response = send(b.build(), step.timeoutSeconds());
        if (response.statusCode() != step.expectedStatus()) {
            throw new StepFailedException("atteso stato HTTP " + step.expectedStatus()
                    + ", ricevuto " + response.statusCode());
        }
        return response.body();
    }

    /**
     * Una scadenza sola per connessione, intestazioni e corpo. Il timeout di {@link HttpRequest}
     * non basta: si ferma alle intestazioni, e un corpo mandato una goccia alla volta terrebbe la
     * catena bloccata per sempre.
     */
    private HttpResponse<String> send(HttpRequest request, int timeoutSeconds) throws StepFailedException {
        AtomicReference<LimitedBody> receiving = new AtomicReference<>();
        CompletableFuture<HttpResponse<String>> exchange = client.sendAsync(request, info -> {
            LimitedBody body = new LimitedBody(info, MAX_BODY_BYTES);
            receiving.set(body);
            return body;
        });
        try {
            return exchange.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException ex) {
            abort(exchange, receiving.get());
            throw new StepFailedException("HTTP non riuscito: tempo scaduto (" + timeoutSeconds + " s)", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            String msg = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
            throw new StepFailedException("HTTP non riuscito: " + msg, cause);
        } catch (InterruptedException ex) {
            abort(exchange, receiving.get());
            Thread.currentThread().interrupt();
            throw new StepFailedException("HTTP non riuscito: interrotto", ex);
        }
    }

    private static void abort(CompletableFuture<?> exchange, LimitedBody body) {
        exchange.cancel(true);
        if (body != null) {
            body.cancel();
        }
    }

    /** La query come è scritta nella catena, con ${nome} al posto dei valori: per i log. */
    private static String readableQuery(Map<String, String> query) {
        return query.isEmpty() ? "" : query.entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("&", "?", ""));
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

    /** Subito: {@code client.close()} aspetterebbe la fine di ogni richiesta ancora aperta. */
    void close() {
        client.shutdownNow();
    }
}
