package it.poliba.decoy.orchestrator.run;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.apache.sshd.client.keyverifier.AcceptAllServerKeyVerifier;
import org.apache.sshd.client.session.ClientSession;

/**
 * Esegue un comando su un server SSH con il client di Apache MINA SSHD: connessione, login con
 * password, un canale "exec", lettura di output e codice d'uscita. Una sessione nuova per ogni step,
 * come farebbe un attaccante che lancia "ssh utente@host comando".
 */
public final class SshStepExecutor implements StepExecutor, AutoCloseable {

    private final SshClient client;

    public SshStepExecutor() {
        client = SshClient.setUpDefaultClient();
        // Si accetta qualsiasi chiave del server: il runner è l'ATTACCANTE e parla solo con bersagli
        // di laboratorio su una rete interna (allowed_targets). Le esche rigenerano le chiavi a ogni
        // reset, quindi un controllo "known_hosts" fallirebbe a ogni catena senza proteggere nulla.
        client.setServerKeyVerifier(AcceptAllServerKeyVerifier.INSTANCE);
        client.start();
    }

    @Override
    public String execute(SshCommand cmd) throws StepFailedException {
        Instant deadline = Instant.now().plus(cmd.timeout()); // un solo tempo per tutto lo step
        try (ClientSession session = client.connect(cmd.user(), cmd.host(), cmd.port())
                .verify(remaining(deadline)).getSession()) {
            session.addPasswordIdentity(cmd.password());
            session.auth().verify(remaining(deadline));
            return runCommand(session, cmd, deadline);
        } catch (IOException ex) {
            // MINA usa IOException (e sottoclassi) per rete, login e tempo scaduto
            throw new StepFailedException(describe(ex), ex);
        }
    }

    private static String runCommand(ClientSession session, SshCommand cmd, Instant deadline)
            throws IOException, StepFailedException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        try (ChannelExec channel = session.createExecChannel(cmd.command())) {
            channel.setOut(out);
            channel.setErr(err);
            channel.open().verify(remaining(deadline));

            Set<ClientChannelEvent> events = channel.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), remaining(deadline));
            if (events.contains(ClientChannelEvent.TIMEOUT)) {
                throw new StepFailedException("tempo scaduto (" + cmd.timeout().toSeconds() + " s) durante il comando");
            }
            Integer exit = channel.getExitStatus();
            if (exit == null) {
                throw new StepFailedException("il server ha chiuso il canale senza codice d'uscita");
            }
            if (exit != 0) {
                throw new StepFailedException("il comando è terminato con codice " + exit + ": "
                        + err.toString(StandardCharsets.UTF_8).strip());
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    /** Tempo rimasto prima della scadenza dello step; almeno 1 ms, perché MINA rifiuta 0. */
    private static Duration remaining(Instant deadline) {
        Duration left = Duration.between(Instant.now(), deadline);
        return left.isNegative() || left.isZero() ? Duration.ofMillis(1) : left;
    }

    private static String describe(IOException ex) {
        String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        return "SSH non riuscito: " + msg;
    }

    @Override
    public void close() throws IOException {
        client.stop();
    }
}
