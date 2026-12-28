package it.poliba.decoy.collector;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ingresso degli eventi: {@code POST /ingest} con {@code Authorization: Bearer <token>} e,
 * nel corpo, l'array JSON che invia Fluent Bit ({@code [{"log": "riga"}, ...]}).
 *
 * <ul>
 *   <li>avvio non ancora completato: 503. Il server web risponde qualche secondo prima che i token
 *       siano nel database: un 401 in quel momento farebbe scartare a Fluent Bit righe buone, mentre
 *       un 503 gliele fa rimandare;
 *   <li>token mancante o sconosciuto: 401, il corpo non viene nemmeno letto;
 *   <li>sorgente oltre la sua soglia di righe al secondo: 429 ({@link SourceThrottle}). Fluent Bit
 *       tiene le righe e le rimanda;
 *   <li>corpo oltre il limite o troppe righe: 413. Fluent Bit scarta le righe rifiutate con 413:
 *       i limiti stanno ben sopra i blocchi che invia (circa 2 MB), servono solo contro altri client;
 *   <li>corpo che non è un array JSON: 400;
 *   <li>altrimenti 200 con il conteggio riga per riga ({@link IngestResult}). Le righe sbagliate
 *       sono contate come respinte ma non fanno fallire la richiesta: Fluent Bit ripeterebbe
 *       all'infinito un invio che non potrà mai riuscire.
 * </ul>
 */
@RestController
public class IngestController {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String BEARER = "Bearer ";

    private final TokenRegistry tokens;
    private final IngestService ingest;
    private final SourceThrottle throttle;
    private final int maxBodyBytes;
    private final int maxRecords;
    private volatile boolean ready;

    public IngestController(TokenRegistry tokens, IngestService ingest, CollectorProperties props,
            SourceThrottle throttle) {
        this.tokens = tokens;
        this.ingest = ingest;
        this.throttle = throttle;
        this.maxBodyBytes = props.maxBodyBytes();
        this.maxRecords = props.maxRecords();
    }

    /** Arriva quando tutte le operazioni di avvio sono finite, compresa la scrittura dei token. */
    @EventListener(ApplicationReadyEvent.class)
    void started() {
        ready = true;
    }

    @PostMapping(path = "/ingest", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> ingest(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletRequest request) throws IOException {
        if (!ready) {
            return starting();
        }
        Optional<Source> source = authorization != null && authorization.startsWith(BEARER)
                ? tokens.find(authorization.substring(BEARER.length()))
                : Optional.empty();
        if (source.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                    .body(error("token mancante o non valido"));
        }
        int wait = throttle.waitSeconds(source.get().trapId());
        if (wait > 0) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(wait))
                    .body(error("troppe righe da questa sorgente: riprovare tra " + wait + " secondi"));
        }
        if (request.getContentLengthLong() > maxBodyBytes) {
            return tooLarge();
        }
        byte[] body;
        try (InputStream in = request.getInputStream()) {
            body = in.readNBytes(maxBodyBytes + 1);
        }
        if (body.length > maxBodyBytes) {
            return tooLarge();
        }

        JsonNode root;
        try {
            root = JSON.readTree(body);
        } catch (RuntimeException ex) {
            return ResponseEntity.badRequest().body(error("il corpo non è JSON"));
        }
        if (root == null || !root.isArray()) {
            return ResponseEntity.badRequest().body(error("il corpo deve essere un array JSON"));
        }
        if (root.size() > maxRecords) {
            return tooLarge();
        }
        List<String> lines = new ArrayList<>(root.size());
        for (JsonNode record : root) {
            JsonNode log = record.get("log");
            lines.add(log != null && log.isString() ? log.asString() : null);
        }
        throttle.charge(source.get().trapId(), lines.size());
        return ResponseEntity.ok(ingest.ingest(source.get(), lines));
    }

    /** Per i controlli di avvio: "ok" solo da quando gli eventi vengono accettati. */
    @GetMapping("/health")
    public ResponseEntity<?> health() {
        return ready ? ResponseEntity.ok("ok") : starting();
    }

    private static ResponseEntity<?> starting() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(error("avvio in corso"));
    }

    private ResponseEntity<?> tooLarge() {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                .body(error("richiesta troppo grande: massimo " + maxBodyBytes + " byte e " + maxRecords + " righe"));
    }

    private static Map<String, String> error(String message) {
        return Map.of("errore", message);
    }
}
