package it.poliba.decoy.orchestrator.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.poliba.decoy.orchestrator.LogCapture;
import it.poliba.decoy.orchestrator.chain.Step;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SSH vero (client e server MINA), senza Docker: gira in pochi secondi anche in CI. */
class SshStepExecutorTest {

    private TestSshServer server;
    private SshStepExecutor executor;

    @BeforeEach
    void start() throws Exception {
        server = new TestSshServer();
        executor = new SshStepExecutor();
    }

    @AfterEach
    void stop() throws Exception {
        executor.close();
        server.close();
    }

    /** Step SSH con valori già pronti (niente ${variabili}): l'executor li usa così come sono. */
    private Step.Ssh step(String host, int port, String password, String cmd, int timeoutSeconds) {
        return new Step.Ssh("uno", "ssh", host + ":" + port, TestSshServer.USER, password, cmd, timeoutSeconds, Map.of());
    }

    @Test
    void restituisceLOutputDelComando() throws Exception {
        String out = executor.execute(step("127.0.0.1", server.port(), TestSshServer.PASSWORD, "cat notes", 10), Map.of());

        assertEquals("TODO\n- vedi /opt/backup/backup.conf\n", out);
    }

    @Test
    void unCodiceDUscitaDiversoDaZeroEUnFallimentoConLoStderr() {
        StepFailedException ex = assertThrows(StepFailedException.class,
                () -> executor.execute(step("127.0.0.1", server.port(), TestSshServer.PASSWORD, "false", 10), Map.of()));

        assertEquals("il comando è terminato con codice 1: permesso negato", ex.getMessage());
    }

    @Test
    void unaPasswordSbagliataEUnFallimentoChiaroESenzaLaPassword() {
        StepFailedException ex = assertThrows(StepFailedException.class,
                () -> executor.execute(step("127.0.0.1", server.port(), "sbagliata", "cat notes", 10), Map.of()));

        assertTrue(ex.getMessage().startsWith("SSH non riuscito"), ex.getMessage());
        assertFalse(ex.getMessage().contains("sbagliata"), "la password non deve finire nei messaggi");
    }

    @Test
    void unComandoBloccatoSiFermaAlTimeout() {
        Instant start = Instant.now();
        StepFailedException ex = assertThrows(StepFailedException.class,
                () -> executor.execute(step("127.0.0.1", server.port(), TestSshServer.PASSWORD, "sleep", 2), Map.of()));

        assertEquals("tempo scaduto (2 s) durante il comando", ex.getMessage());
        assertTrue(Duration.between(start, Instant.now()).toSeconds() < 5, "deve fermarsi vicino ai 2 s");
    }

    @Test
    void neiLogRestanoINomiDelleVariabiliNonIValori() throws Exception {
        Step.Ssh step = new Step.Ssh("uno", "ssh", "127.0.0.1:" + server.port(), "${utente}", "${pw}",
                "cat ${file}", 10, Map.of());
        try (LogCapture log = new LogCapture()) {
            executor.execute(step, Map.of("utente", TestSshServer.USER, "pw", TestSshServer.PASSWORD, "file", "notes"));

            assertTrue(log.text().contains("${utente}@127.0.0.1:" + server.port() + " $ cat ${file}"), log.text());
            assertFalse(log.text().contains("notes"), log.text());
            assertFalse(log.text().contains(TestSshServer.PASSWORD), log.text());
        }
    }

    /**
     * Il runner è un attaccante che conosce solo la password: le chiavi SSH di chi lancia i test non
     * devono c'entrare, altrimenti la stessa catena cambia da un computer all'altro.
     */
    @Test
    void leChiaviSshDelComputerNonSonoOfferte(@TempDir Path home) throws Exception {
        Path key = privateFile(home, "id_ecdsa");
        try (OutputStream out = Files.newOutputStream(key)) {
            OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(
                    KeyPairGenerator.getInstance("EC").generateKeyPair(), "prova", null, out);
        }

        runWithHome(home);

        assertEquals(List.of(), server.offeredKeys(), "nessuna chiave deve essere offerta al server");
    }

    /** Un "HostName" in ~/.ssh/config manderebbe la catena fuori da allowed_targets. */
    @Test
    void laConfigurazioneSshDelComputerNonCambiaIlBersaglio(@TempDir Path home) throws Exception {
        Files.writeString(privateFile(home, "config"), "Host *\n  HostName altro.host.invalid\n");

        runWithHome(home);

        assertEquals(Set.of(TestSshServer.USER), server.usersSeen(), "la connessione è andata altrove");
    }

    /** File in ~/.ssh con i permessi che la libreria pretende (cartella 700, file 600). */
    private static Path privateFile(Path home, String name) throws IOException {
        Path dir = Files.createDirectory(home.resolve(".ssh"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        return Files.createFile(dir.resolve(name),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    }

    /**
     * Esegue una catena in un processo Java a parte con quella cartella di casa: la libreria la legge
     * una volta sola per processo, quindi dentro questa JVM la casa finta verrebbe ignorata.
     */
    private void runWithHome(Path home) throws Exception {
        Path chain = Files.writeString(home.resolve("catena.yaml"), """
                scenario_id: solo-password
                description: Un comando con la sola password
                allowed_targets: ["127.0.0.1:%1$d"]
                steps:
                  - {id: uno, type: ssh, target: "127.0.0.1:%1$d", user: %2$s, password: %3$s,
                     command: cat notes, timeout_seconds: 10}
                expected: {alerts: []}
                """.formatted(server.port(), TestSshServer.USER, TestSshServer.PASSWORD));
        Path output = home.resolve("uscita.txt");
        Process java = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Duser.home=" + home, "-cp", System.getProperty("java.class.path"),
                "it.poliba.decoy.orchestrator.Main", "run", chain.toString())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        assertTrue(java.waitFor(60, TimeUnit.SECONDS), "il processo non è terminato");
        assertEquals(0, java.exitValue(), () -> read(output));
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException ex) {
            return ex.toString();
        }
    }

    @Test
    void unBersaglioSpentoEUnFallimentoNonUnBlocco() throws Exception {
        int closedPort = server.port();
        server.close(); // nessuno ascolta più su quella porta

        StepFailedException ex = assertThrows(StepFailedException.class,
                () -> executor.execute(step("127.0.0.1", closedPort, "x", "cat notes", 5), Map.of()));
        assertTrue(ex.getMessage().startsWith("SSH non riuscito"), ex.getMessage());
    }
}
