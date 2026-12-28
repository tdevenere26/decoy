package it.poliba.decoy.collector;

import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Nasconde le credenziali scritte dentro i comandi e le risposte SSH prima di salvarle (RS17).
 *
 * <p>Riconosce le forme in cui una password compare di solito: una variabile ({@code PGPASSWORD=...},
 * {@code DB_PASSWORD=...}), un'opzione ({@code --password=...}, {@code sshpass -p ...}, {@code -u
 * utente:...}) e un indirizzo ({@code https://utente:...@server}). Se il valore è un honeytoken resta
 * leggibile: è la prova di che cosa è stato rubato. Per saperlo basta l'impronta nel catalogo.
 * Una password in un'altra forma, per esempio come argomento qualsiasi, non si distingue dal resto.
 */
@Component
@ConfigurationProperties("decoy.collector.honeytokens")
public class CredentialMask implements ApplicationRunner {

    static final String HIDDEN = "[nascosto]";

    private static final Logger LOG = LoggerFactory.getLogger(CredentialMask.class);
    /** Il gruppo "v" è il valore da nascondere, senza le virgolette. */
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(?:\\b\\w*(?:passw(?:or)?d|passwd|pwd|secret|token|api_?key)\\w*(?:=| ?: ?)"
            + "|--(?:password|passwd|pass|token)[= ]\\s*|\\bsshpass\\s+-p\\s*|\\bcurl\\b[^|;&]*?\\s-u\\s*['\"]?[^\\s:'\"]+:"
            + "|\\bmysql(?:dump)?\\b[^|;&]*?\\s-p(?=\\S))(?<q>['\"]?)(?<v>[^\\s'\"]+)"
            + "|://[^\\s:/@]+:(?<u>[^\\s@/]+)@");

    private final JdbcClient db;
    private Map<String, String> values = Map.of();

    public CredentialMask(JdbcClient db) {
        this.db = db;
    }

    /** Valori degli honeytoken già piazzati ("HT-01" -> password), dal .env. */
    public void setValues(Map<String, String> values) {
        this.values = Map.copyOf(values);
    }

    /** Il catalogo riceve solo l'impronta. Cambia se nel .env è cambiato il valore. */
    @Override
    public void run(ApplicationArguments args) {
        values.forEach((id, value) -> {
            if (!value.isBlank()) {
                db.sql("UPDATE honeytokens SET value = ? WHERE honeytoken_id = ?")
                        .params(TokenRegistry.sha256(value), id).update();
            }
        });
        LOG.info("honeytoken riconoscibili negli eventi: {}",
                db.sql("SELECT count(*) FROM honeytokens WHERE value IS NOT NULL").query(Long.class).single());
    }

    void apply(ObjectNode event) {
        if (event.path("event_type").asString("").startsWith("ssh_") && event.get("payload") instanceof ObjectNode payload) {
            for (String field : new String[] {"command", "text"}) {
                JsonNode v = payload.get(field);
                if (v != null && v.isString()) {
                    payload.put(field, hide(v.asString(), this::isHoneytoken));
                }
            }
        }
    }

    static String hide(String text, Predicate<String> isHoneytoken) {
        Matcher m = SECRET.matcher(text);
        StringBuilder out = null;
        int from = 0;
        while (m.find()) {
            String group = m.group("v") != null ? "v" : "u";
            String value = m.group(group);
            // una variabile ("$PASS") non è una credenziale: è il suo nome
            if (value.startsWith("$") || isHoneytoken.test(value)) {
                continue;
            }
            out = out == null ? new StringBuilder() : out;
            out.append(text, from, m.start(group)).append(HIDDEN);
            from = m.end(group);
        }
        return out == null ? text : out.append(text, from, text.length()).toString();
    }

    private boolean isHoneytoken(String value) {
        return db.sql("SELECT count(*) FROM honeytokens WHERE value = ?")
                .param(TokenRegistry.sha256(value)).query(Long.class).single() > 0;
    }
}
