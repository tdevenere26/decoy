package it.poliba.decoy.orchestrator.chain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * La sintassi ${nome} delle catene. Punto chiave di sicurezza: solo i nomi MINUSCOLI sono variabili
 * della catena; ${HOME}, ${PATH} e simili (maiuscole) non vengono toccati e arrivano intatti alla
 * shell dell'esca. Questa copertura stava nel runner; ora che la sostituzione vive qui, sta qui.
 */
class TemplateTest {

    @Test
    void renderSostituisceSoloINomiMinuscoliELasciaQuelliDellaShell() {
        String out = Template.render("echo ${saluto} ${HOME} $PATH", Map.of("saluto", "ciao"));

        assertEquals("echo ciao ${HOME} $PATH", out);
    }

    @Test
    void referencedVarsIgnoraINomiMaiuscoli() {
        assertEquals(Set.of("conf_path"), Template.referencedVars("cat ${conf_path} ${HOME}"));
    }

    @Test
    void unaVariabileDiCatenaSenzaValoreEUnErrore() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> Template.render("${manca}", Map.of()));

        assertTrue(ex.getMessage().contains("manca"), ex.getMessage());
    }

    @Test
    void renderPuoCodificareIValoriMaNonIlTestoDellaCatena() {
        assertEquals("/a/<x>", Template.render("/a/${v}", Map.of("v", "x"), v -> "<" + v + ">"));
    }

    @Test
    void maskRimetteINomiAlPostoDeiValori() {
        assertEquals("utente ${user}, password ${pw} rifiutata",
                Template.mask("utente admin, password Estate2024! rifiutata", Map.of("user", "admin", "pw", "Estate2024!")));
    }

    @Test
    void maskTrovaAncheIlValoreCodificatoPerLUrl() {
        assertEquals("GET /x?p=${pw} e /y/${pw}",
                Template.mask("GET /x?p=a+b%26c e /y/a%20b%26c", Map.of("pw", "a b&c")));
    }

    /** Se un valore è contenuto in un altro vince il più lungo: del segreto non deve restare un pezzo. */
    @Test
    void maskParteDalValorePiuLungo() {
        assertEquals("letto ${pw}", Template.mask("letto admin-2026", Map.of("user", "admin", "pw", "admin-2026")));
    }

    @Test
    void maskNonToccaIValoriDiUnODueCaratteri() {
        assertEquals("SQLSTATE 28P01", Template.mask("SQLSTATE 28P01", Map.of("n", "1", "vuota", "")));
    }
}
