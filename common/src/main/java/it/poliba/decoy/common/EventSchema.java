package it.poliba.decoy.common;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;

/**
 * Controlla un evento contro lo schema comune {@code schemas/event.schema.json}.
 *
 * <p>Il collettore chiama {@link #validate(JsonNode)} su ogni evento dopo averlo tradotto dalla
 * riga di log della sorgente: un evento con errori non entra nel database.
 */
public final class EventSchema {

    private static final String SCHEMA_RESOURCE = "/event.schema.json";

    private final Schema schema = loadSchema();

    /**
     * Errori dell'evento, uno per riga ("/campo: messaggio"); lista vuota se l'evento è valido.
     */
    public List<String> validate(JsonNode event) {
        return schema.validate(event).stream().map(EventSchema::describe).toList();
    }

    private static String describe(Error error) {
        String where = error.getInstanceLocation().toString();
        return (where.isEmpty() ? "(radice dell'evento)" : where) + ": " + error.getMessage();
    }

    private static Schema loadSchema() {
        try (InputStream in = EventSchema.class.getResourceAsStream(SCHEMA_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(SCHEMA_RESOURCE + " non è nel classpath: controlla common/pom.xml");
            }
            // Messaggi sempre in italiano, come nell'orchestratore: altrimenti la lingua cambia
            // tra il Mac (italiano) e GitHub (inglese).
            // formatAssertionsEnabled: nella bozza 2020-12 "format" (uuid, date-time, ipv4) è solo
            // un'annotazione e la libreria NON lo controlla. Senza questa riga "999.1.1.1" passa
            // come indirizzo valido (lo dimostrano i test di EventSchemaTest).
            SchemaRegistryConfig config = SchemaRegistryConfig.builder()
                    .locale(Locale.ITALIAN)
                    .formatAssertionsEnabled(true)
                    .build();
            return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                    builder -> builder.schemaRegistryConfig(config)).getSchema(in);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
