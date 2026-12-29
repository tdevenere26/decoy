package it.poliba.decoy.collector;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Token delle sorgenti (RS3): uno per trappola, nel database solo come impronta SHA-256.
 *
 * <p>Una trappola aggiunta come plugin (RF2) non è nella configurazione: il suo token arriva dalla
 * variabile {@code COLLECTOR_TOKEN_<TIPO>}, per esempio COLLECTOR_TOKEN_FTP.
 *
 * <p>All'avvio i token della configurazione sostituiscono quelli salvati: un token tolto dal
 * .env smette subito di funzionare.
 */
@Component
public class TokenRegistry implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(TokenRegistry.class);
    /** Almeno 32 caratteri "sicuri" negli header HTTP: un token corto si indovina. */
    static final Pattern TOKEN_FORMAT = Pattern.compile("^[A-Za-z0-9._~-]{32,128}$");

    private final JdbcClient db;
    private final Map<String, String> tokens;
    private final Environment env;

    public TokenRegistry(JdbcClient db, CollectorProperties props, Environment env) {
        this.db = db;
        this.tokens = props.tokens();
        this.env = env;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        db.sql("DELETE FROM trap_tokens").update();
        Map<String, String> all = new TreeMap<>(tokens);
        db.sql("SELECT trap_id, trap_type FROM traps").query((rs, i) -> new Source(rs.getString(1), rs.getString(2))).list()
                .forEach(s -> all.computeIfAbsent(s.trapId(),
                        id -> env.getProperty("COLLECTOR_TOKEN_" + s.trapType().toUpperCase(Locale.ROOT))));
        for (Map.Entry<String, String> t : all.entrySet()) {
            String trapId = t.getKey();
            String token = t.getValue();
            if (token == null || token.isBlank()) {
                LOG.warn("sorgente {} spenta: nessun token configurato", trapId);
                continue;
            }
            if (!TOKEN_FORMAT.matcher(token).matches()) {
                throw new IllegalStateException("token di " + trapId
                        + " non valido: servono da 32 a 128 caratteri tra A-Z a-z 0-9 . _ ~ -");
            }
            int n = db.sql("INSERT INTO trap_tokens(trap_id, token_hash) SELECT trap_id, ? FROM traps WHERE trap_id = ?")
                    .params(sha256(token), trapId).update();
            if (n != 1) {
                throw new IllegalStateException("token per una trappola che non esiste: " + trapId);
            }
        }
        List<String> attive = db.sql("SELECT trap_id FROM trap_tokens ORDER BY trap_id").query(String.class).list();
        LOG.info("sorgenti attive: {}", attive);
    }

    /** Sorgente del token presentato, se è uno dei token attivi. */
    public Optional<Source> find(String token) {
        if (token == null || !TOKEN_FORMAT.matcher(token).matches()) {
            return Optional.empty();
        }
        return db.sql("""
                SELECT t.trap_id, t.trap_type FROM trap_tokens k JOIN traps t ON t.trap_id = k.trap_id
                WHERE k.token_hash = ?""")
                .param(sha256(token))
                .query((rs, i) -> new Source(rs.getString(1), rs.getString(2)))
                .optional();
    }

    static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
