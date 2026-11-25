package it.poliba.decoy.sshproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.stream.Stream;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.apache.sshd.client.keyverifier.AcceptAllServerKeyVerifier;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.util.net.SshdSocketAddress;
import org.apache.sshd.core.CoreModuleProperties;
import org.apache.sshd.server.SshServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Prova il proxy dall'esterno: un "attaccante" (client MINA) si collega al proxy, che inoltra
 * verso un finto bersaglio in memoria.
 */
class ProxyServerTest {

    private static final Duration T = Duration.ofSeconds(10);

    @TempDir Path recordings;
    @TempDir Path keys;

    private FakeTarget target;
    private SshClient proxyToTarget;
    private SshServer proxy;
    private SshClient attacker;

    @BeforeEach
    void setUp() throws Exception {
        start(new FakeTarget());
    }

    /**
     * Proxy con UN solo thread di rete lato server e lato client: se qualcosa blocca un thread di
     * rete, il test se ne accorge subito invece che solo sotto carico.
     */
    private void start(FakeTarget fake) throws Exception {
        target = fake;
        ProxyConfig cfg = new ProxyConfig(
                0, "127.0.0.1", target.port(), recordings, keys.resolve("hostkey.pem"),
                "OpenSSH_9.2p1 Debian-2+deb12u10", Duration.ofSeconds(5));
        proxyToTarget = ProxyServer.createTargetClient();
        CoreModuleProperties.NIO_WORKERS.set(proxyToTarget, 1);
        proxyToTarget.start();
        proxy = ProxyServer.create(cfg, proxyToTarget);
        CoreModuleProperties.NIO_WORKERS.set(proxy, 1);
        proxy.setHost("127.0.0.1");
        proxy.start();

        attacker = SshClient.setUpDefaultClient();
        attacker.setServerKeyVerifier(AcceptAllServerKeyVerifier.INSTANCE);
        attacker.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        attacker.stop();
        proxy.stop(true);
        proxyToTarget.stop();
        target.close();
    }

    private ClientSession login(String password) throws Exception {
        ClientSession s = attacker.connect(FakeTarget.USER, "127.0.0.1", proxy.getPort())
                .verify(T).getSession();
        s.addPasswordIdentity(password);
        s.auth().verify(T);
        return s;
    }

    private List<Path> casts() throws Exception {
        try (Stream<Path> files = Files.list(recordings)) {
            return files.filter(p -> p.toString().endsWith(".cast")).toList();
        }
    }

    private String onlyCast() throws Exception {
        // il file viene chiuso subito dopo la fine della sessione: attendo che compaia
        for (int i = 0; i < 50 && casts().isEmpty(); i++) {
            Thread.sleep(100);
        }
        List<Path> c = casts();
        assertEquals(1, c.size(), "attesa esattamente una registrazione");
        return Files.readString(c.get(0));
    }

    @Test
    void wrongPasswordIsRejectedAndNothingIsRecorded() throws Exception {
        assertThrows(Exception.class, () -> login("sbagliata"));
        assertTrue(casts().isEmpty());
    }

    @Test
    void bannerLooksLikeOpenSsh() throws Exception {
        try (ClientSession s = login(FakeTarget.PASSWORD)) {
            assertEquals("SSH-2.0-OpenSSH_9.2p1 Debian-2+deb12u10", s.getServerVersion());
        }
    }

    @Test
    void execIsForwardedWithOutputExitCodeAndRecording() throws Exception {
        try (ClientSession s = login(FakeTarget.PASSWORD)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ChannelExec ch = s.createExecChannel("echo ciao")) {
                ch.setOut(out);
                ch.open().verify(T);
                ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), T);
                assertEquals(0, ch.getExitStatus());
            }
            assertEquals("ciao\n", out.toString(StandardCharsets.UTF_8));
        }
        String cast = onlyCast();
        assertTrue(cast.contains("\"command\":\"echo ciao\""), cast);
        assertTrue(cast.contains("\"o\",\"ciao\\n\""), cast);
    }

    @Test
    void exitCodeOfTargetIsPropagated() throws Exception {
        try (ClientSession s = login(FakeTarget.PASSWORD);
                ChannelExec ch = s.createExecChannel("exit 3")) {
            ch.open().verify(T);
            ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), T);
            assertEquals(3, ch.getExitStatus());
        }
    }

    @Test
    void interactiveShellRecordsInputAndOutput() throws Exception {
        try (ClientSession s = login(FakeTarget.PASSWORD);
                ChannelShell ch = s.createShellChannel()) {
            ch.setUsePty(false);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ch.setIn(new ByteArrayInputStream("echo prova\nexit\n".getBytes(StandardCharsets.UTF_8)));
            ch.setOut(out);
            ch.open().verify(T);
            ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), T);
            assertEquals("> echo prova\n", out.toString(StandardCharsets.UTF_8));
        }
        String cast = onlyCast();
        assertTrue(cast.contains("\"i\",\"echo prova\\n"), cast);
        assertTrue(cast.contains("\"o\",\"> echo prova\\n\""), cast);
    }

    @Test
    void windowResizeIsForwardedAndRecorded() throws Exception {
        try (ClientSession s = login(FakeTarget.PASSWORD);
                ChannelShell ch = s.createShellChannel()) {
            ch.setUsePty(true);
            ch.setPtyColumns(100);
            ch.setPtyLines(30);
            java.io.PipedOutputStream keys = new java.io.PipedOutputStream();
            ch.setIn(new java.io.PipedInputStream(keys));
            ByteArrayOutputStream screen = new ByteArrayOutputStream();
            ch.setOut(screen);
            ch.open().verify(T);
            keys.write("ciao\n".getBytes(StandardCharsets.UTF_8));
            keys.flush();
            for (int i = 0; i < 50 && !screen.toString(StandardCharsets.UTF_8).contains("ciao"); i++) {
                Thread.sleep(100); // la sessione è attiva quando l'esca risponde
            }
            ch.sendWindowChange(132, 43);
            Thread.sleep(300);
            keys.write("exit\n".getBytes(StandardCharsets.UTF_8));
            keys.flush();
            ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), T);
        }
        String cast = onlyCast();
        assertTrue(cast.contains("\"width\":100,\"height\":30"), cast);
        assertTrue(cast.contains("\"r\",\"132x43\""), cast);
    }

    @Test
    void zeroSizedTerminalGetsValidHeader() throws Exception {
        // "ssh -tt" senza terminale vero dichiara 0x0 e TERM vuoto: l'intestazione
        // deve restare valida per i player asciicast (larghezza e altezza > 0)
        try (ClientSession s = login(FakeTarget.PASSWORD);
                ChannelShell ch = s.createShellChannel()) {
            ch.setUsePty(true);
            ch.setPtyType("");
            ch.setPtyColumns(0);
            ch.setPtyLines(0);
            ch.setIn(new ByteArrayInputStream("exit\n".getBytes(StandardCharsets.UTF_8)));
            ch.setOut(new ByteArrayOutputStream());
            ch.open().verify(T);
            ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), T);
        }
        String header = onlyCast().lines().findFirst().orElseThrow();
        assertTrue(header.contains("\"width\":80,\"height\":24"), header);
        assertTrue(!header.contains("\"TERM\":\"\""), header);
    }

    @Test
    void attackerThatStopsReadingDoesNotStallOtherSessions() throws Exception {
        // un attaccante che non legge l'output non deve bloccare i thread di rete del proxy
        try (ClientSession slow = login(FakeTarget.PASSWORD);
                ChannelExec flood = slow.createExecChannel("flood")) {
            flood.open().verify(T); // nessuno legge getInvertedOut(): la finestra si riempie
            Thread.sleep(1000);
            long t0 = System.nanoTime();
            try (ClientSession other = attacker.connect(FakeTarget.USER, "127.0.0.1", proxy.getPort())
                            .verify(Duration.ofSeconds(5)).getSession();
                    ) {
                other.addPasswordIdentity(FakeTarget.PASSWORD);
                other.auth().verify(Duration.ofSeconds(5));
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (ChannelExec ch = other.createExecChannel("echo ok")) {
                    ch.setOut(out);
                    ch.open().verify(Duration.ofSeconds(5));
                    ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), Duration.ofSeconds(5));
                }
                assertEquals("ok\n", out.toString(StandardCharsets.UTF_8));
            }
            assertTrue((System.nanoTime() - t0) < 5_000_000_000L, "seconda sessione troppo lenta");
        }
    }

    @Test
    void slowWrongPasswordsDoNotDelayCorrectLogin() throws Exception {
        tearDown();
        start(new FakeTarget(Duration.ofSeconds(3)));
        // 3 tentativi sbagliati in parallelo, ognuno rifiutato dall'esca dopo 3 s (brute force)
        List<Thread> brute = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            brute.add(Thread.ofVirtual().start(() -> {
                try (ClientSession s = attacker.connect(FakeTarget.USER, "127.0.0.1", proxy.getPort())
                        .verify(T).getSession()) {
                    s.addPasswordIdentity("sbagliata");
                    s.auth().verify(T);
                } catch (Exception expected) {
                    // atteso: password sbagliata
                }
            }));
        }
        Thread.sleep(300);
        long t0 = System.nanoTime();
        try (ClientSession s = login(FakeTarget.PASSWORD)) {
            assertTrue(s.isAuthenticated());
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(ms < 2000, "login corretto rallentato dal brute force: " + ms + " ms");
        for (Thread t : brute) {
            t.join();
        }
    }

    @Test
    void idleSessionsAreNotCutByTheProxy() {
        // OpenSSH non chiude le sessioni inattive; MINA di default sì, dopo 10 minuti
        assertEquals(Duration.ZERO, CoreModuleProperties.IDLE_TIMEOUT.getRequired(proxy));
        assertEquals(Duration.ZERO, CoreModuleProperties.IDLE_TIMEOUT.getRequired(proxyToTarget));
    }

    @Test
    void onlyPasswordAuthenticationIsOffered() {
        // l'esca offre solo "password": il proxy non deve offrire anche keyboard-interactive
        assertNull(proxy.getKeyboardInteractiveAuthenticator());
        assertNull(proxy.getPublickeyAuthenticator());
    }

    @Test
    void sftpSubsystemIsRefused() throws Exception {
        try (ClientSession s = login(FakeTarget.PASSWORD);
                var ch = s.createSubsystemChannel("sftp")) {
            ch.open().verify(T);
            // il proxy risponde "failure" alla richiesta del subsystem e il canale viene chiuso
            var events = ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), T);
            assertTrue(events.contains(ClientChannelEvent.CLOSED), "atteso CLOSED, eventi: " + events);
            assertTrue(!ch.isOpen(), "il canale sftp non deve restare aperto");
        }
    }

    @Test
    void portForwardingThroughProxyIsRefused() throws Exception {
        // il proxy sta su due reti: se accettasse il forwarding, l'attaccante
        // potrebbe usarlo per raggiungere la rete di gestione
        try (ClientSession s = login(FakeTarget.PASSWORD)) {
            var ch = s.createDirectTcpipChannel(
                    new SshdSocketAddress("127.0.0.1", 0),
                    new SshdSocketAddress("127.0.0.1", target.port()));
            assertThrows(Exception.class, () -> ch.open().verify(T));
            assertThrows(Exception.class, () -> s.startRemotePortForwarding(
                    new SshdSocketAddress("0.0.0.0", 0), new SshdSocketAddress("127.0.0.1", 9)));
        }
    }
}
