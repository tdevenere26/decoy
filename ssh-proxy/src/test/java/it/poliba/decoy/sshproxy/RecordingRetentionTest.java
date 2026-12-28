package it.poliba.decoy.sshproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Conservazione delle registrazioni (RS15). */
class RecordingRetentionTest {

    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");

    @TempDir Path dir;

    private Path file(String name, Duration age) throws Exception {
        Path f = Files.writeString(dir.resolve(name), "x");
        Files.setLastModifiedTime(f, FileTime.from(NOW.minus(age)));
        return f;
    }

    private RecordingRetention keeping(Duration keep) {
        return new RecordingRetention(dir, keep, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void cancellaSoloLeRegistrazioniScadute() throws Exception {
        Path old = file("vecchia.cast", Duration.ofDays(91));
        Path recent = file("recente.cast", Duration.ofDays(89));
        Path other = file("altro.txt", Duration.ofDays(400));

        assertEquals(1, keeping(Duration.ofDays(90)).deleteExpired());

        assertFalse(Files.exists(old));
        assertTrue(Files.exists(recent));
        assertTrue(Files.exists(other), "si cancellano solo i .cast");
    }

    @Test
    void zeroNonCancellaNulla() throws Exception {
        Path old = file("vecchia.cast", Duration.ofDays(4000));
        assertEquals(0, keeping(Duration.ZERO).deleteExpired());
        assertTrue(Files.exists(old));
    }

    @Test
    void cartellaMancanteNonFaCadereIlProxy() {
        assertEquals(0, new RecordingRetention(dir.resolve("manca"), Duration.ofDays(1), Clock.systemUTC()).deleteExpired());
    }
}
