package it.poliba.decoy.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class TechniqueMapTest {

    private final TechniqueMap map = new TechniqueMap();

    private ObjectNode event(String type) {
        ObjectNode e = JsonMapper.builder().build().createObjectNode();
        e.put("event_type", type);
        map.apply(e);
        return e;
    }

    @Test
    void assegnaLaTecnica() {
        assertEquals("T1190", event("sql_injection").path("mitre_technique").asString(""));
        assertEquals("T1078", event("login_success").path("mitre_technique").asString(""));
    }

    @Test
    void eventoNonElencatoSenzaTecnica() {
        assertFalse(event("ssh_command").has("mitre_technique"));
    }
}
