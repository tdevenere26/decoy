package it.poliba.decoy.collector;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
 *   <li>token mancante o sconosciuto: 401, il corpo non viene nemmeno letto;
 *   <li>corpo oltre il limite o troppe righe: 413 (politica di rifiuto contro il sovraccarico);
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
    private final int maxBodyBytes;
    private final int maxRecords;

    public IngestController(TokenRegistry tokens, IngestService ingest, CollectorProperties props) {
        this.tokens = tokens;
        this.ingest = ingest;
        this.maxBodyBytes = props.maxBodyBytes();
        this.maxRecords = props.maxRecords();
    }

    @PostMapping(path = "/ingest", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> ingest(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletRequest request) throws IOException {
        Optional<Source> source = authorization != null && authorization.startsWith(BEARER)
                ? tokens.find(authorization.substring(BEARER.length()))
                : Optional.empty();
        if (source.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                    .body(error("token mancante o non valido"));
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
        return ResponseEntity.ok(ingest.ingest(source.get(), lines));
    }

    /** Per i controlli di avvio: non dice nulla oltre a "sono vivo". */
    @GetMapping("/health")
    public String health() {
        return "ok";
    }

    private ResponseEntity<?> tooLarge() {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                .body(error("richiesta troppo grande: massimo " + maxBodyBytes + " byte e " + maxRecords + " righe"));
    }

    private static Map<String, String> error(String message) {
        return Map.of("errore", message);
    }
}
