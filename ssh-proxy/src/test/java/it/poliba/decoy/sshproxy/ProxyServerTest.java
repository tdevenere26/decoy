package it.poliba.decoy.sshproxy;

import tools.jackson.databind.json.JsonMapper;

import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.assertFalse;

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
    @TempDir Path logs;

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
                0, "127.0.0.1", target.port(), recordings, logs.resolve("events.jsonl"),
                keys.resolve("hostkey.pem"),
                "OpenSSH_9.2p1 Debian-2+deb12u10", Duration.ofSeconds(5), Duration.ZERO, new Honeytokens(java.util.List.of("Honey-1234")));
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

    /**
     * Eventi scritti dal proxy, attendendo che compaiano (sono scritti da altri thread). Inizio e fine
     * della connessione hanno prove proprie: qui restano fuori.
     */
    private List<JsonNode> events(int atLeast) throws Exception {
        Path f = logs.resolve("events.jsonl");
        JsonMapper json = JsonMapper.builder().build();
        List<JsonNode> found = List.of();
        for (int i = 0; i < 50 && found.size() < atLeast; i++) {
            Thread.sleep(i == 0 ? 0 : 100);
            found = Files.exists(f) ? Files.readAllLines(f).stream().map(json::readTree)
                    .filter(e -> !e.get("type").asString().startsWith("ssh.connection.")).toList() : List.of();
        }
        return found;
    }

    private static List<String> types(List<JsonNode> ev) {
        return ev.stream().map(e -> e.get("type").asString()).toList();
    }

    @Test
    void loginFallitoDiventaUnEventoSenzaPassword() throws Exception {
        assertThrows(Exception.class, () -> login("password-sbagliata-123"));
        List<JsonNode> ev = events(1);
        assertEquals(List.of("ssh.auth.failed"), types(ev));
        JsonNode e = ev.get(0);
        assertEquals(FakeTarget.USER, e.get("username").asString());
        assertEquals("127.0.0.1", e.get("src_ip").asString());
        assertEquals("credenziali-errate", e.get("details").get("reason").asString());
        assertTrue(e.get("client_version").asString().startsWith("SSH-2.0-"), e.toString());
        assertTrue(e.get("conn").asString().startsWith("ssh-"), e.toString());
        assertFalse(Files.readString(logs.resolve("events.jsonl")).contains("password-sbagliata-123"));
    }

    @Test
    void comandoProduceLoginAperturaEChiusuraConLaStessaConnessione() throws Exception {
        try (ClientSession s = login(FakeTarget.PASSWORD);
                ChannelExec ch = s.createExecChannel("exit 3")) {
            ch.open().verify(T);
            ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), T);
        }
        List<JsonNode> ev = events(3);
        assertEquals(List.of("ssh.auth.success", "ssh.session.open", "ssh.session.close"), types(ev));
        String conn = ev.get(0).get("conn").asString();
        assertTrue(ev.stream().allMatch(e -> e.get("conn").asString().equals(conn)), ev.toString());
        assertEquals("exit 3", ev.get(1).get("details").get("command").asString());
        assertEquals(3, ev.get(2).get("details").get("exit").asInt());
        String cast = onlyCastFile().getFileName().toString();
        assertEquals(cast, ev.get(1).get("details").get("recording").asString());
        assertEquals(cast, ev.get(2).get("details").get("recording").asString());
        assertFalse(Files.readString(logs.resolve("events.jsonl")).contains(FakeTarget.PASSWORD),
                "nemmeno la password giusta va negli eventi");
    }

    @Test
    void usernameConACapoNonCreaRigheFinte() throws Exception {
        String evil = "root\n{\"type\":\"ssh.auth.success\"}";
        ClientSession s = attacker.connect(evil, "127.0.0.1", proxy.getPort()).verify(T).getSession();
        s.addPasswordIdentity("x");
        assertThrows(Exception.class, () -> s.auth().verify(T));
        s.close(true);
        List<JsonNode> ev = events(1);
        assertEquals(List.of("ssh.auth.failed"), types(ev));
        assertEquals(evil, ev.get(0).get("username").asString());
        assertEquals(1, events(1).size());
    }

    @Test
    void comandiEOutputArrivanoDalVivoELaPasswordRestaNascosta() throws Exception {
        try (ClientSession s = login(FakeTarget.PASSWORD);
                ChannelShell ch = s.createShellChannel()) {
            ch.setUsePty(false);
            java.io.PipedOutputStream keys = new java.io.PipedOutputStream();
            ch.setIn(new java.io.PipedInputStream(keys));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ch.setOut(out);
            ch.open().verify(T);
            keys.write("echo prova\n".getBytes(StandardCharsets.UTF_8));
            keys.flush();
            // a sessione ancora aperta ci sono già il comando e il suo output
            List<JsonNode> live = events(4);
            assertEquals(List.of("ssh.auth.success", "ssh.session.open", "ssh.input", "ssh.output"),
                    types(live), live.toString());
            assertEquals("echo prova", live.get(2).get("details").get("text").asString());
            assertEquals("> echo prova\n", live.get(3).get("details").get("text").asString());

            keys.write("sudo\n".getBytes(StandardCharsets.UTF_8));
            keys.flush();
            for (int i = 0; i < 50 && !out.toString(StandardCharsets.UTF_8).contains("password for"); i++) {
                Thread.sleep(100);
            }
            keys.write("Segreta-123\nexit\n".getBytes(StandardCharsets.UTF_8));
            keys.flush();
            ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), T);
        }
        List<JsonNode> ev = events(9);
        assertEquals("ssh.session.close", ev.get(ev.size() - 1).get("type").asString(), ev.toString());
        List<String> inputs = ev.stream().filter(e -> e.get("type").asString().equals("ssh.input"))
                .map(e -> e.get("details").get("text").asString()).toList();
        assertEquals(List.of("echo prova", "sudo", LiveTranscript.MASK, "exit"), inputs);
        String outputs = ev.stream().filter(e -> e.get("type").asString().equals("ssh.output"))
                .map(e -> e.get("details").get("text").asString()).reduce("", String::concat);
        assertEquals("> echo prova\n[sudo] password for admin: \nSorry, try again.\n", outputs);
        assertFalse(Files.readString(logs.resolve("events.jsonl")).contains("Segreta-123"));
        long last = 0;
        String cast = onlyCastFile().getFileName().toString();
        for (JsonNode e : ev.subList(2, ev.size() - 1)) {
            long seq = e.get("details").get("seq").asLong();
            assertTrue(seq > last, ev.toString());
            last = seq;
            assertEquals(cast, e.get("details").get("recording").asString());
        }
    }

    private Path onlyCastFile() throws Exception {
        onlyCast();
        return casts().get(0);
    }

    private List<String> tipi() throws Exception {
        Path f = logs.resolve("events.jsonl");
        return Files.exists(f) ? Files.readAllLines(f).stream()
                .map(l -> JsonMapper.builder().build().readTree(l)).map(n -> n.get("type").asString()
                        + (n.path("details").has("reason") ? ":" + n.path("details").get("reason").asString() : "")).toList()
                : List.of();
    }

    private void attendi(String tipo) throws Exception {
        for (int i = 0; i < 100 && !tipi().contains(tipo); i++) {
            Thread.sleep(100);
        }
        assertTrue(tipi().contains(tipo), tipo + " in " + tipi());
    }

    @Test
    void ogniConnessioneHaInizioEFine() throws Exception {
        try (ClientSession s = login(FakeTarget.PASSWORD)) {
            assertEquals("ssh.connection.open", tipi().get(0));
        }
        attendi("ssh.connection.close:chiusura");
    }

    @Test
    void chiNonCompletaIlLoginVaInTimeout() throws Exception {
        CoreModuleProperties.AUTH_TIMEOUT.set(proxy, Duration.ofSeconds(1));
        try (ClientSession s = attacker.connect(FakeTarget.USER, "127.0.0.1", proxy.getPort()).verify(T).getSession()) {
            attendi("ssh.connection.close:timeout");
        }
    }

    @Test
    void ilSegnaleDiVitaSmetteConLEsca() throws Exception {
        ProxyConfig cfg = new ProxyConfig(0, "127.0.0.1", target.port(), recordings, logs.resolve("vita.jsonl"),
                keys.resolve("hostkey.pem"), "x", Duration.ofSeconds(2), Duration.ZERO, new Honeytokens(java.util.List.of("Honey-1234")));
        TargetHeartbeat h = new TargetHeartbeat(cfg, new SessionEvents(cfg.eventsFile(), java.time.Clock.systemUTC()));
        assertTrue(h.beat());
        target.close();
        assertFalse(h.beat());
        assertEquals(1, Files.readAllLines(cfg.eventsFile()).size());
    }
}
