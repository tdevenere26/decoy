package it.poliba.decoy.orchestrator.chain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * L'ordine scritto nello YAML si conserva: i parametri di una richiesta partono sempre nello stesso
 * ordine e due esecuzioni della stessa catena sono uguali. Map.copyOf cambia ordine a ogni avvio
 * di Java; con dieci chiavi un ordine giusto per caso è trascurabile.
 */
class StepTest {

    private static final List<String> KEYS = List.of("j", "a", "i", "b", "h", "c", "g", "d", "f", "e");

    private static Map<String, String> ordered() {
        Map<String, String> m = new LinkedHashMap<>();
        KEYS.forEach(k -> m.put(k, "v-" + k));
        return m;
    }

    private static List<String> keys(Map<String, String> m) {
        return List.copyOf(m.keySet());
    }

    @Test
    void queryFormEdExtractConservanoLOrdine() {
        Step.Http http = new Step.Http("a", "http", "h:80", "GET", "/", ordered(), ordered(), 200, 1, ordered());

        assertEquals(KEYS, keys(http.query()));
        assertEquals(KEYS, keys(http.form()));
        assertEquals(KEYS, keys(http.extract()));
        assertEquals(KEYS, keys(new Step.Ssh("a", "ssh", "h:22", "u", "p", "c", 1, ordered()).extract()));
        assertEquals(KEYS, keys(new Step.Db("a", "db", "h:5432", "u", "p", "d", "q", 1, ordered()).extract()));
    }

    @Test
    void leVarsDellaCatenaConservanoLOrdine() {
        Chain chain = new Chain("a", "a", List.of("h:80"), ordered(), List.of(), new Chain.Expected(List.of()));

        assertEquals(KEYS, keys(chain.vars()));
    }

    @Test
    void leMappeSonoCopieNonModificabili() {
        Map<String, String> source = ordered();
        Step.Ssh step = new Step.Ssh("a", "ssh", "h:22", "u", "p", "c", 1, source);
        source.clear();

        assertEquals(KEYS, keys(step.extract()));
        assertThrows(UnsupportedOperationException.class, () -> step.extract().put("x", "y"));
    }
}
