package it.poliba.decoy.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TerminalSanitizerTest {

    @Test
    void togliColoriETitoloDellaFinestra() {
        var s = new TerminalSanitizer();
        assertEquals("ciao mondo\n", s.clean("\u001b[31mciao\u001b[0m \u001b]0;titolo\u0007mondo\n"));
    }

    @Test
    void sequenzaSpezzataTraDueEventi() {
        var s = new TerminalSanitizer();
        assertEquals("a", s.clean("a\u001b[3"));
        assertEquals("b", s.clean("1mb"));
    }

    @Test
    void stringaMaiChiusaNonNascondeIlRestoDellaSessione() {
        var s = new TerminalSanitizer();
        // OSC senza BEL né ST: prima della correzione spariva tutto quello che seguiva
        assertEquals("\nrm -rf /tmp/x\n", s.clean("\u001b]0;titolo senza fine\nrm -rf /tmp/x\n"));
    }

    @Test
    void stringaMaiChiusaSenzaACapoFiniscePerLunghezza() {
        var s = new TerminalSanitizer();
        String lunga = "x".repeat(TerminalSanitizer.MAX_STRING + 1);
        assertEquals("dopo", s.clean("\u001bP" + lunga + "dopo"));
    }

    @Test
    void caratteriDiControlloEBidiTolti() {
        var s = new TerminalSanitizer();
        assertEquals("ab\tc", s.clean("a\u0000b\t\u202Ec\r"));
    }
}
