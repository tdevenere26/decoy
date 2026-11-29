package it.poliba.decoy.orchestrator.chain;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Legge una catena da file e la controlla, in tre fasi:
 *
 * <ol>
 *   <li>YAML → albero (errori di sintassi YAML);
 *   <li>albero → chain.schema.json (errori di forma: campi mancanti, tipi, nomi sbagliati);
 *   <li>albero → {@link Chain} → {@link ChainRules} (errori di logica).
 * </ol>
 *
 * <p>Si ferma alla prima fase che fallisce, ma dentro una fase riporta tutti gli errori.
 */
public final class ChainLoader {

    /** Lo schema è copiato nel jar da schemas/ (vedi orchestrator/pom.xml): una sola copia nel repo. */
    private static final String SCHEMA_RESOURCE = "/chain.schema.json";

    private final YAMLMapper yaml = YAMLMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE) // timeout_seconds -> timeoutSeconds
            .build();
    private final Schema schema = loadSchema();

    /** @throws IOException il file non esiste o non si può leggere (diverso da "catena sbagliata") */
    public Chain load(Path file) throws IOException, InvalidChainException {
        String name = file.getFileName().toString();
        String text = Files.readString(file);

        JsonNode tree;
        try {
            tree = yaml.readTree(text);
        } catch (JacksonException ex) {
            throw new InvalidChainException(name, List.of("YAML non leggibile: " + ex.getOriginalMessage()));
        }
        if (tree == null || tree.isMissingNode() || tree.isNull()) {
            throw new InvalidChainException(name, List.of("il file è vuoto"));
        }

        List<String> schemaErrors = schema.validate(tree).stream().map(ChainLoader::describe).toList();
        if (!schemaErrors.isEmpty()) {
            throw new InvalidChainException(name, schemaErrors);
        }

        Chain chain = yaml.treeToValue(tree, Chain.class);
        List<String> ruleErrors = ChainRules.check(chain);
        if (!ruleErrors.isEmpty()) {
            throw new InvalidChainException(name, ruleErrors);
        }
        return chain;
    }

    /** Il messaggio della libreria non dice DOVE: aggiungo il percorso dentro lo YAML. */
    private static String describe(Error error) {
        String where = error.getInstanceLocation().toString();
        return (where.isEmpty() ? "(radice del file)" : where) + ": " + error.getMessage();
    }

    private static Schema loadSchema() {
        try (InputStream in = ChainLoader.class.getResourceAsStream(SCHEMA_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(SCHEMA_RESOURCE + " non è nel classpath: controlla orchestrator/pom.xml");
            }
            // Messaggi della libreria sempre in italiano: senza questa riga la lingua dipende dal
            // computer (italiano sul Mac, inglese su GitHub) e gli stessi errori cambierebbero testo.
            SchemaRegistryConfig config = SchemaRegistryConfig.builder().locale(Locale.ITALIAN).build();
            return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                    builder -> builder.schemaRegistryConfig(config)).getSchema(in);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
