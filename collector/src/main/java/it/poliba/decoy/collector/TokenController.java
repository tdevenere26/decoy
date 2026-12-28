package it.poliba.decoy.collector;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * Creazione, elenco e revoca degli honeytoken (RF6, RS8). Il valore si vede una volta sola, nella
 * risposta alla creazione: nel catalogo resta l'impronta SHA-256.
 *
 * <p>Creare il token non lo piazza nell'esca: va scritto nel posto indicato da {@code placed_in}
 * ("trappola:posto"). Un "link" si usa come percorso su un'esca web o git
 * ({@code http://intranet.local/<valore>}) e il suo uso si riconosce da solo (HoneytokenLinks). Una
 * "credenziale" o un "segreto" si riconoscono quando vengono letti, se il posto è un documento,
 * un file o un repository dell'esca (HoneytokenReads); perché se ne riconosca anche l'USO serve
 * un'esca che la accetti (per il database: un ruolo in {@code decoy.collector.db-honeytoken-roles}).
 */
@RestController
public class TokenController {

    public record NewToken(String type, String placed_in) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** Limiti dello schema evento: un token fuori da questi darebbe eventi d'uso respinti. */
    private static final int MAX_ID = 99;
    private static final Pattern PLACED_IN = Pattern.compile("([a-z]+-[0-9]{2}):(?=.*\\S)\\P{Cntrl}+");
    private static final int MAX_PLACED_IN = 50;
    private static final long LOCK = 0x4445434f59_03L;

    private static final Set<String> TYPES = Set.of("credenziale", "link", "segreto");

    private static final Logger LOG = LoggerFactory.getLogger(TokenController.class);
    private static final int MIN_ADMIN_TOKEN = 32;

    private final JdbcClient db;
    private final String adminToken;
    private final SecureRandom random = new SecureRandom();

    public TokenController(JdbcClient db, @Value("${decoy.collector.admin-token:}") String adminToken) {
        this.db = db;
        this.adminToken = adminToken;
        if (!adminToken.isEmpty() && adminToken.length() < MIN_ADMIN_TOKEN) {
            LOG.warn("COLLECTOR_ADMIN_TOKEN più corto di {} caratteri: l'API degli honeytoken resta chiusa", MIN_ADMIN_TOKEN);
        }
    }

    @Transactional
    @PostMapping("/tokens")
    public ResponseEntity<?> create(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody(required = false) byte[] body) {
        if (!allowed(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        NewToken t; // letto solo dopo il controllo del token: chi non è autorizzato riceve sempre 401
        try {
            t = JSON.readValue(body == null ? new byte[0] : body, NewToken.class);
        } catch (RuntimeException ex) {
            t = null;
        }
        if (t == null || t.type() == null || !TYPES.contains(t.type())) {
            return error(HttpStatus.BAD_REQUEST, "type deve essere uno tra credenziale, link, segreto");
        }
        Matcher place = PLACED_IN.matcher(t.placed_in() == null ? "" : t.placed_in());
        if (!place.matches() || t.placed_in().length() > MAX_PLACED_IN || !trapExists(place.group(1))) {
            return error(HttpStatus.BAD_REQUEST, "placed_in deve essere \"trappola:posto\", con una trappola esistente e al massimo "
                    + MAX_PLACED_IN + " caratteri (es. web-01:/documenti/nota.txt)");
        }
        // due creazioni insieme calcolerebbero lo stesso numero
        db.sql("SELECT pg_advisory_xact_lock(?)").param(LOCK).query((rs, i) -> 0).list();
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return db.sql("""
                INSERT INTO honeytokens(honeytoken_id, type, value, placed_in)
                SELECT 'HT-' || lpad(n::text, 2, '0'), ?, ?, ?
                FROM (SELECT COALESCE(max(substring(honeytoken_id from 4)::int), 0) + 1 AS n
                      FROM honeytokens) x
                WHERE n <= ?
                RETURNING honeytoken_id""")
                .params(t.type(), TokenRegistry.sha256(value), t.placed_in(), MAX_ID)
                .query(String.class).optional()
                .<ResponseEntity<?>>map(id -> ResponseEntity.status(HttpStatus.CREATED)
                        .body(Map.of("id", id, "value", value)))
                .orElseGet(() -> error(HttpStatus.CONFLICT, "catalogo pieno: lo schema evento ammette token fino a HT-" + MAX_ID
                        + " e il numero di un token revocato non si riusa"));
    }

    @GetMapping("/tokens")
    public ResponseEntity<List<Map<String, Object>>> list(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (!allowed(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(db.sql("""
                SELECT honeytoken_id, type, placed_in, revoked, created_at
                FROM honeytokens ORDER BY honeytoken_id""").query().listOfRows());
    }

    @PostMapping("/tokens/{id}/revoca")
    public ResponseEntity<Void> revoke(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable("id") String id) {
        if (!allowed(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        int n = db.sql("UPDATE honeytokens SET revoked = TRUE WHERE honeytoken_id = ?").param(id).update();
        return n == 1 ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    private boolean trapExists(String trapId) {
        return db.sql("SELECT count(*) FROM traps WHERE trap_id = ?").param(trapId).query(Long.class).single() == 1;
    }

    private static ResponseEntity<?> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("errore", message));
    }

    private boolean allowed(String authorization) {
        return adminToken.length() >= MIN_ADMIN_TOKEN && authorization != null && MessageDigest.isEqual(
                ("Bearer " + adminToken).getBytes(StandardCharsets.UTF_8),
                authorization.getBytes(StandardCharsets.UTF_8));
    }
}
