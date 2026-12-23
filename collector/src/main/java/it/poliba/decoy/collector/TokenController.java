package it.poliba.decoy.collector;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Creazione, elenco e revoca degli honeytoken (RF6, RS8). */
@RestController
public class TokenController {

    public record NewToken(String type, String placed_in) {}

    private static final Set<String> TYPES = Set.of("credenziale", "link", "segreto");

    private final JdbcClient db;
    private final String adminToken;
    private final SecureRandom random = new SecureRandom();

    public TokenController(JdbcClient db, @Value("${decoy.collector.admin-token:}") String adminToken) {
        this.db = db;
        this.adminToken = adminToken;
    }

    @PostMapping("/tokens")
    public ResponseEntity<?> create(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody NewToken t) {
        if (!allowed(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (t.type() == null || !TYPES.contains(t.type())
                || t.placed_in() == null || t.placed_in().isBlank() || t.placed_in().length() > 50) {
            return ResponseEntity.badRequest().build();
        }
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return db.sql("""
                INSERT INTO honeytokens(honeytoken_id, type, value, placed_in)
                SELECT 'HT-' || lpad(n::text, 2, '0'), ?, ?, ?
                FROM (SELECT COALESCE(max(substring(honeytoken_id from 4)::int), 0) + 1 AS n
                      FROM honeytokens) x
                WHERE n <= 99
                RETURNING honeytoken_id""")
                .params(t.type(), TokenRegistry.sha256(value), t.placed_in())
                .query(String.class).optional()
                .<ResponseEntity<?>>map(id -> ResponseEntity.status(HttpStatus.CREATED)
                        .body(Map.of("id", id, "value", value)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.CONFLICT).build());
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

    private boolean allowed(String authorization) {
        return adminToken.length() >= 32 && authorization != null && MessageDigest.isEqual(
                ("Bearer " + adminToken).getBytes(StandardCharsets.UTF_8),
                authorization.getBytes(StandardCharsets.UTF_8));
    }
}
