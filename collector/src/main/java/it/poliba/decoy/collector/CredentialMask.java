package it.poliba.decoy.collector;

import it.poliba.decoy.common.CredentialText;
import java.util.Map;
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
 * Nasconde le credenziali scritte dentro i comandi e le risposte SSH prima di salvarle (RS17). Le forme
 * riconosciute sono in {@link CredentialText}. Se il valore è un honeytoken resta leggibile: è la prova di
 * che cosa è stato rubato. Per saperlo basta l'impronta nel catalogo. Il proxy ha già fatto lo stesso con i
 * token del .env; qui si conoscono anche quelli creati dopo.
 */
@Component
@ConfigurationProperties("decoy.collector.honeytokens")
public class CredentialMask implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(CredentialMask.class);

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
                    payload.put(field, CredentialText.hide(v.asString(), this::isHoneytoken));
                }
            }
        }
    }

    private boolean isHoneytoken(String value) {
        return db.sql("SELECT count(*) FROM honeytokens WHERE value = ?")
                .param(TokenRegistry.sha256(value)).query(Long.class).single() > 0;
    }
}
