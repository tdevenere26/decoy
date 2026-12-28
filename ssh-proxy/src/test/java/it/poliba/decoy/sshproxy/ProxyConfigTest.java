package it.poliba.decoy.sshproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProxyConfigTest {

    @Test
    void defaultsAreApplied() {
        ProxyConfig c = ProxyConfig.fromEnv(Map.of("TARGET_HOST", "ssh-trap"));
        assertEquals(2222, c.listenPort());
        assertEquals("ssh-trap", c.targetHost());
        assertEquals(22, c.targetPort());
        assertEquals(Path.of("/recordings"), c.recordingsDir());
        assertEquals(Path.of("/var/log/decoy/ssh/events.jsonl"), c.eventsFile());
        assertEquals(Path.of("/var/lib/ssh-proxy/hostkey.pem"), c.hostKeyFile());
        assertEquals("OpenSSH_9.2p1 Debian-2+deb12u10", c.serverIdentification());
        assertEquals(Duration.ofSeconds(10), c.connectTimeout());
    }

    @Test
    void valuesFromEnvironmentOverrideDefaults() {
        ProxyConfig c = ProxyConfig.fromEnv(Map.of(
                "TARGET_HOST", "x", "LISTEN_PORT", "22", "TARGET_PORT", "2200",
                "CONNECT_TIMEOUT_SECONDS", "3"));
        assertEquals(22, c.listenPort());
        assertEquals(2200, c.targetPort());
        assertEquals(Duration.ofSeconds(3), c.connectTimeout());
    }

    @Test
    void missingTargetHostIsAnError() {
        assertThrows(IllegalArgumentException.class, () -> ProxyConfig.fromEnv(Map.of()));
    }

    @Test
    void invalidPortIsAnError() {
        assertThrows(IllegalArgumentException.class,
                () -> ProxyConfig.fromEnv(Map.of("TARGET_HOST", "x", "LISTEN_PORT", "abc")));
        assertThrows(IllegalArgumentException.class,
                () -> ProxyConfig.fromEnv(Map.of("TARGET_HOST", "x", "TARGET_PORT", "70000")));
    }

    @Test
    void conservazioneDelleRegistrazioni() {
        assertEquals(Duration.ZERO, ProxyConfig.fromEnv(Map.of("TARGET_HOST", "x")).recordingsRetention());
        assertEquals(Duration.ofDays(90),
                ProxyConfig.fromEnv(Map.of("TARGET_HOST", "x", "RECORDINGS_RETENTION", "P90D")).recordingsRetention());
        assertThrows(IllegalArgumentException.class,
                () -> ProxyConfig.fromEnv(Map.of("TARGET_HOST", "x", "RECORDINGS_RETENTION", "90 giorni")));
        assertThrows(IllegalArgumentException.class,
                () -> ProxyConfig.fromEnv(Map.of("TARGET_HOST", "x", "RECORDINGS_RETENTION", "-P1D")));
    }
}
