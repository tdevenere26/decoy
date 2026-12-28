package it.poliba.decoy.orchestrator.chain;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Uno step di una catena. Tre tipi, un record ciascuno; il campo {@code type} dello YAML decide
 * quale (vedi le annotazioni qui sotto). È un'interfaccia sigillata ({@code sealed}): i tipi
 * possibili sono solo questi tre, e il compilatore lo sa, quindi lo switch nel dispatcher
 * ({@link it.poliba.decoy.orchestrator.run.StepExecutors}) deve coprirli tutti.
 *
 * <p>Solo dati: la forma è garantita da chain.schema.json e la logica da {@link ChainRules}.
 * I campi con ${variabile} sono diversi per tipo, e {@link ChainRules} li legge con
 * {@link #variableTexts()}.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type", visible = true)
@JsonSubTypes({
    @JsonSubTypes.Type(value = Step.Ssh.class, name = "ssh"),
    @JsonSubTypes.Type(value = Step.Http.class, name = "http"),
    @JsonSubTypes.Type(value = Step.Db.class, name = "db"),
})
public sealed interface Step permits Step.Ssh, Step.Http, Step.Db {

    String id();

    String type();

    /** host:porta del bersaglio. Mai una ${variabile}: lo schema lo vieta, così il controllo su
     *  allowed_targets è definitivo prima che la catena parta. */
    String target();

    int timeoutSeconds();

    Map<String, String> extract();

    /** I testi che possono contenere ${variabile}, per il controllo di {@link ChainRules}. */
    Iterable<String> variableTexts();

    /**
     * Copia non modificabile nell'ordine dello YAML; null diventa una mappa vuota. {@code Map.copyOf}
     * cambia ordine a ogni avvio di Java: i parametri di una richiesta partirebbero ogni volta in un
     * ordine diverso.
     */
    static Map<String, String> ordered(Map<String, String> map) {
        return map == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(map));
    }

    /** Step SSH: esegue un comando con login a password. */
    record Ssh(String id, String type, String target, String user, String password,
            String command, int timeoutSeconds, Map<String, String> extract) implements Step {

        public Ssh {
            extract = ordered(extract);
        }

        @Override
        public Iterable<String> variableTexts() {
            return java.util.List.of(user, password, command);
        }
    }

    /** Step HTTP: una richiesta al pannello web, con la sessione (cookie) tenuta tra gli step. */
    record Http(String id, String type, String target, String method, String path,
            Map<String, String> query, Map<String, String> form, int expectedStatus,
            int timeoutSeconds, Map<String, String> extract) implements Step {

        public Http {
            query = ordered(query);
            form = ordered(form);
            extract = ordered(extract);
        }

        @Override
        public Iterable<String> variableTexts() {
            java.util.List<String> texts = new java.util.ArrayList<>();
            texts.add(path);
            texts.addAll(query.values());
            texts.addAll(form.values());
            return texts;
        }
    }

    /** Step DB: una query su PostgreSQL con login a password. */
    record Db(String id, String type, String target, String user, String password,
            String database, String query, int timeoutSeconds, Map<String, String> extract)
            implements Step {

        public Db {
            extract = ordered(extract);
        }

        @Override
        public Iterable<String> variableTexts() {
            return java.util.List.of(user, password, query);
        }
    }
}
