package it.poliba.decoy.collector.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.node.ObjectNode;

class WebAdapterTest {

    private final WebAdapter adapter = new WebAdapter();

    private List<ObjectNode> translateAll() {
        return RealLogs.lines("web-events.jsonl").stream()
                .map(l -> adapter.translate(l).orElseThrow()).toList();
    }

    @Test
    void ogniRigaVeraDelPannelloDiventaIlTipoGiusto() {
        List<String> types = translateAll().stream().map(e -> e.get("event_type").asString()).toList();
        assertEquals(List.of("login_attempt", "login_success", "sql_injection", "path_traversal",
                "path_traversal", "page_view", "logout", "auth_denied"), types);
    }

    private String loginType(String type, String details) {
        return adapter.translate("{\"ts\":\"2026-12-28T10:00:00Z\",\"type\":\"" + type + "\",\"src_ip\":\"10.89.2.5\","
                + "\"details\":" + details + "}").orElseThrow().get("event_type").asString();
    }

    @Test
    void sqlInjectionNelLogin() {
        assertEquals("sql_injection", loginType("web.login.success", "{\"username\":\"admin' --\",\"utente\":\"admin\"}"));
        assertEquals("sql_injection", loginType("web.login.failed", "{\"username\":\"x' OR '1'='1\"}"));
        assertEquals("sql_injection", loginType("web.login.success", "{\"username\":\"admin\",\"password_injection\":true}"));
        assertEquals("login_attempt", loginType("web.login.failed", "{\"username\":\"n.d'amico\"}"));
        assertEquals("login_success", loginType("web.login.success", "{\"username\":\"l.caputo\"}"));
    }

    @Test
    void campiComuniDallaRiga() {
        ObjectNode e = translateAll().get(0);
        assertEquals("2026-12-23T09:59:24.785713036Z", e.get("timestamp").asString());
        assertEquals("172.21.0.6", e.get("source_ip").asString());
        assertEquals("sqlmap/1.8", e.get("fingerprint").get("user_agent").asString());
        assertEquals("web.login.failed", e.get("payload").get("source_type").asString());
        assertEquals("admin", e.get("payload").get("username").asString());
    }

    @Test
    void ilCampoTrapDellaRigaNonDecideLOrigine() {
        // l'adattatore non scrive trap_id/trap_type: li mette il collettore dal token
        ObjectNode e = translateAll().get(0);
        assertFalse(e.has("trap_id"));
        assertFalse(e.has("trap_type"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"zzz' UNION SELECT 1 --", "a\" or 1=1", "x; drop table clienti",
            "1 /* commento */", "SELECT", "pg_sleep(5)"})
    void ricercheConSqlInjection(String q) {
        assertTrue(WebAdapter.isSqlInjection(q), q);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Rossi", "via Roma 3", "Selezione Srl", "unione sportiva", "Ferramenta Bianchi"})
    void ricercheNormali(String q) {
        assertFalse(WebAdapter.isSqlInjection(q), q);
    }

    @ParameterizedTest
    @ValueSource(strings = {"D'Amico", "dell'Orto", "L'Aquila", "D'Amico Rossi", "Officina D'Amico & C. dell'Orto S.r.l.",
            "O'Brien", "Forno dell'Union", "Select", "Select Srl", "Union Food", "Drop Shipping Italia", "Insert Coin"})
    void nomiConApostrofoOParoleInglesiNonSonoAttacchi(String q) {
        assertFalse(WebAdapter.isSqlInjection(q), q);
    }

    @ParameterizedTest
    @ValueSource(strings = {"' UNION SELECT 1,2 --", "x' union all select null", "' OR '1'='1", "' OR 1=1--", "admin'--",
            "'; DROP TABLE clienti", "Rossi'", "'", "D'Amico'", "D'Amico' OR 'a'='a", "x'or'a'like'a", "d'or nome like'A",
            "1 UNION(SELECT 1)", "sleep(5)", "' AND SLEEP(5)#", "1/**/or/**/1", "select password from utenti",
            "drop table clienti", "delete from clienti", "insert into clienti values (1)", "UNION"})
    void attacchiVeriAncoraRiconosciuti(String q) {
        assertTrue(WebAdapter.isSqlInjection(q), q);
    }

    @Test
    void ricercaLunghissimaNonBloccaIlCollettore() {
        String q = "d'or ".repeat(3000) + "select ".repeat(2000);
        org.junit.jupiter.api.Assertions.assertTimeout(java.time.Duration.ofSeconds(1), () -> WebAdapter.isSqlInjection(q));
    }

    @Test
    void rigaNonJsonRespinta() {
        assertThrows(BadLineException.class, () -> adapter.translate("non sono json"));
    }

    @Test
    void tipoSconosciutoRespinto() {
        assertThrows(BadLineException.class, () -> adapter.translate(
                "{\"ts\":\"2026-12-23T09:59:24Z\",\"type\":\"web.altro\",\"src_ip\":\"10.0.0.1\",\"details\":{}}"));
    }

    @Test
    void dataNonIsoRespinta() {
        assertThrows(BadLineException.class, () -> adapter.translate(
                "{\"ts\":\"ieri\",\"type\":\"web.logout\",\"src_ip\":\"10.0.0.1\",\"details\":{}}"));
    }
}
