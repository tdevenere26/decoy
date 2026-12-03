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
}
