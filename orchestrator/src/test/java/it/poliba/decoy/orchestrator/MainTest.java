package it.poliba.decoy.orchestrator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** I codici d'uscita sono il contratto con la CI: 0 = verde, altrimenti rosso. */
class MainTest {

    private static final String VALID = "../scenarios/esempio.yaml";
    private static final String INVALID = "src/test/resources/chains/invalid/target-non-autorizzato.yaml";

    @Test
    void validateDiUnaCatenaCorrettaRestituisceZero() {
        assertEquals(Main.OK, Main.execute(new String[] {"validate", VALID}));
    }

    @Test
    void validateRestituisceDueSeAncheUnSoloFileESbagliato() {
        assertEquals(Main.INVALID, Main.execute(new String[] {"validate", VALID, INVALID}));
    }

    @Test
    void runNonContattaNessunoSeLaCatenaNonEValida() {
        assertEquals(Main.INVALID, Main.execute(new String[] {"run", INVALID}));
    }

    @Test
    void unFileCheNonEsisteEUnErroreNonUnCrash() {
        assertEquals(Main.INVALID, Main.execute(new String[] {"validate", "non-esiste.yaml"}));
    }

    @Test
    void unComandoSconosciutoRestituisceDue() {
        assertEquals(Main.INVALID, Main.execute(new String[] {"lancia", VALID}));
    }

    /** Su stdout va solo il JSON (lo legge chains.sh); i log vanno su stderr. */
    private record Output(int code, String stdout) {}

    private static Output execute(String stdin, String... args) {
        InputStream in = System.in;
        PrintStream out = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setIn(new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)));
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            return new Output(Main.execute(args), captured.toString(StandardCharsets.UTF_8));
        } finally {
            System.setIn(in);
            System.setOut(out);
        }
    }

    @Test
    void unErroreNonPrevistoDuranteLaCatenaRestituisceUnoEIlRapporto() {
        Output o = execute("", "run", "src/test/resources/chains/valid/porta-impossibile.yaml");

        assertEquals(Main.STEP_FAILED, o.code());
        JsonNode report = JsonMapper.shared().readTree(o.stdout());
        assertEquals("porta-impossibile", report.get("scenario").asString());
        assertTrue(report.get("run_id").asString().matches("[0-9a-f]{20}"), o.stdout());
        assertEquals("fallita", report.get("esito").asString());
        assertEquals("fallita", report.get("step").get(0).get("esito").asString());
        assertEquals("non_eseguito", report.get("step").get(1).get("esito").asString());
        assertEquals(1, o.stdout().strip().lines().count(), "una riga sola: lo script la inserisce in un altro JSON");
        assertFalse(o.stdout().contains("Segretissima-1"), o.stdout());
    }

    private static final String RUN = """
            {"scenario":"esempio-ssh","run_id":"0123456789abcdef0123","inizio":"2026-12-28T10:00:00Z",
             "fine":"2026-12-28T10:00:02Z","esito":"riuscita","step":[]}""";
    private static final String LOGIN = """
            {"trap_type":"ssh","mitre_technique":"T1078"}""";
    private static final String SHELL = """
            {"trap_type":"ssh","mitre_technique":"T1059.004"}""";
    private static final String FILE = """
            {"trap_type":"ssh","mitre_technique":"T1552.001"}""";

    private static String collected(String events) {
        return """
                {"run":%s,"ip":"10.89.32.11","raccolta_completa":true,"eventi_dal_runner":3,
                 "allarmi":[{"alarm_id":"a","attacker_ip":"10.89.32.11","opened_by":"login_success","eventi":[%s]}]}"""
                .formatted(RUN, events);
    }

    @Test
    void compareRestituisceZeroEIlReportSeAttesoERilevatoCoincidono() {
        Output o = execute(collected(LOGIN + "," + SHELL + "," + FILE), "compare", VALID);

        assertEquals(Main.OK, o.code(), o.stdout());
        JsonNode report = JsonMapper.shared().readTree(o.stdout());
        assertEquals("superata", report.get("esito").asString());
        assertEquals("0123456789abcdef0123", report.get("run_id").asString());
        assertEquals("10.89.32.11", report.get("ip").asString());
        for (String field : List.of("scenario", "inizio", "fine", "step", "atteso", "osservato", "mancanti", "in_piu")) {
            assertTrue(report.has(field), "manca " + field + ": " + o.stdout());
        }
    }

    @Test
    void compareRestituisceTreSeNonCoincidono() {
        Output o = execute(collected(LOGIN + "," + SHELL), "compare", VALID);

        assertEquals(3, o.code());
        JsonNode missing = JsonMapper.shared().readTree(o.stdout()).get("mancanti");
        assertEquals("[{\"technique\":\"T1552.001\",\"trap\":\"ssh\"}]", missing.toString());
    }

    @Test
    void compareRestituisceDueSeIDatiNonSonoLeggibiliOSonoIncompleti() {
        assertEquals(Main.INVALID, execute("non è json", "compare", VALID).code());
        assertEquals(Main.INVALID, execute("", "compare", VALID).code());
        assertEquals(Main.INVALID, execute("{}", "compare", VALID).code(), "senza «allarmi» non si può dire «nessuno»");
    }
}
