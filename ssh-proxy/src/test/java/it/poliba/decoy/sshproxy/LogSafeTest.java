package it.poliba.decoy.sshproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LogSafeTest {

    @Test
    void controlCharactersCannotForgeLogLines() {
        assertEquals("admin?2026-11-25 login-riuscito user=root",
                LogSafe.of("admin\n2026-11-25 login-riuscito user=root"));
        assertEquals("a?[31mb", LogSafe.of("a\u001b[31mb"));
    }

    @Test
    void longValuesAreCut() {
        String s = LogSafe.of("x".repeat(500));
        assertTrue(s.length() <= 65, "lunghezza " + s.length());
        assertTrue(s.endsWith("…"));
    }

    @Test
    void nullIsPrintable() {
        assertEquals("null", LogSafe.of(null));
    }
}
