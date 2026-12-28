package it.poliba.decoy.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class EventSchemaTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final EventSchema schema = new EventSchema();

    private static ObjectNode example(String name) throws IOException {
        try (InputStream in = EventSchemaTest.class.getResourceAsStream("/examples/" + name)) {
            if (in == null) {
                throw new IllegalStateException("esempio mancante: " + name);
            }
            return (ObjectNode) JSON.readTree(in);
        }
    }

    /** Errori dell'esempio web dopo aver applicato la modifica. */
    private List<String> errorsAfter(Consumer<ObjectNode> change) throws IOException {
        ObjectNode e = example("web-event.json");
        change.accept(e);
        return schema.validate(e);
    }

    private static void assertRejectedAt(List<String> errors, String field) {
        assertTrue(errors.stream().anyMatch(s -> s.startsWith(field)),
                "atteso un errore su " + field + ", trovati: " + errors);
    }

    @ParameterizedTest
    @ValueSource(strings = {"web-event.json", "ssh-event.json", "db-event.json", "git-event.json"})
    void gliEsempiDelleQuattroEscheSonoValidi(String name) throws IOException {
        assertEquals(List.of(), schema.validate(example(name)));
    }

    @Test
    void campoObbligatorioMancante() throws IOException {
        List<String> errors = errorsAfter(e -> e.remove("source_ip"));
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.get(0).contains("source_ip"), errors.toString());
    }

    @Test
    void campoSconosciutoRespinto() throws IOException {
        assertRejectedAt(errorsAfter(e -> e.put("trap", "web-01")), "(radice dell'evento)");
    }

    @Test
    void trapIdPiuLungoDellaColonnaDelDatabase() throws IOException {
        // varchar(10) in traps.trap_id: "web-panel-01" non entrerebbe nel database
        assertRejectedAt(errorsAfter(e -> e.put("trap_id", "web-panel-01")), "/trap_id");
    }

    @Test
    void trapTypeNuovoAmmessoSeBenScritto() throws IOException {
        // un tipo di trappola nuovo non deve richiedere una modifica dello schema (RF2)
        assertEquals(List.of(), errorsAfter(e -> e.put("trap_type", "ftp")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"FTP", "f", "9ftp", "ftp-server", "ftp server", "tipolunghissimo", ""})
    void trapTypeMalScritto(String type) throws IOException {
        assertRejectedAt(errorsAfter(e -> e.put("trap_type", type)), "/trap_type");
    }

    @Test
    void eventTypeSconosciuto() throws IOException {
        assertRejectedAt(errorsAfter(e -> e.put("event_type", "web.login.failed")), "/event_type");
    }

    @Test
    void chainRunIdOltreVentiCaratteri() throws IOException {
        // varchar(20) in events.chain_run_id
        assertRejectedAt(errorsAfter(e -> e.put("chain_run_id", "a".repeat(21))), "/chain_run_id");
    }

    @Test
    void chainRunIdConCaratteriNonAmmessi() throws IOException {
        assertRejectedAt(errorsAfter(e -> e.put("chain_run_id", "run 1;drop")), "/chain_run_id");
    }

    @Test
    void indirizzoNonIpv4() throws IOException {
        assertRejectedAt(errorsAfter(e -> e.put("source_ip", "999.1.1.1")), "/source_ip");
    }

    @Test
    void eventIdNonUuid() throws IOException {
        assertRejectedAt(errorsAfter(e -> e.put("event_id", "evento-1")), "/event_id");
    }

    @Test
    void timestampNonIso() throws IOException {
        assertRejectedAt(errorsAfter(e -> e.put("timestamp", "25/11/2026 19:05")), "/timestamp");
    }

    @Test
    void tecnicaMitreMalFormata() throws IOException {
        assertRejectedAt(errorsAfter(e -> e.put("mitre_technique", "T190")), "/mitre_technique");
    }

    @Test
    void honeytokenConIdNonDelCatalogo() throws IOException {
        assertRejectedAt(errorsAfter(e -> e.set("honeytoken",
                JSON.createObjectNode().put("token_id", "segreto").put("location", "x"))),
                "/honeytoken/token_id");
    }

    @Test
    void honeytokenSenzaPosizione() throws IOException {
        assertRejectedAt(errorsAfter(e -> e.set("honeytoken",
                JSON.createObjectNode().put("token_id", "HT-01"))), "/honeytoken");
    }

    @Test
    void bannerSshOltreIlLimiteDelProtocollo() throws IOException {
        JsonNode fp = JSON.createObjectNode().put("ssh_banner", "S".repeat(256));
        assertRejectedAt(errorsAfter(e -> e.set("fingerprint", fp)), "/fingerprint/ssh_banner");
    }
}
