package it.poliba.decoy.orchestrator.run;

import it.poliba.decoy.orchestrator.chain.Step;
import it.poliba.decoy.orchestrator.chain.Template;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.auth.password.UserAuthPasswordFactory;
import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.apache.sshd.client.config.hosts.HostConfigEntryResolver;
import org.apache.sshd.client.keyverifier.AcceptAllServerKeyVerifier;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.keyprovider.KeyIdentityProvider;
import org.apache.sshd.core.CoreModuleProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Esegue un comando su un server SSH con il client di Apache MINA SSHD: connessione, login con
 * password, un canale "exec", lettura di output e codice d'uscita. Una sessione nuova per ogni step,
 * come farebbe un attaccante che lancia "ssh utente@host comando".
 */
final class SshStepExecutor implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(SshStepExecutor.class);

    private final SshClient client;

    SshStepExecutor() {
        this(null);
    }

    /** @param banner versione annunciata al server, senza "SSH-2.0-"; null = quella della libreria */
    SshStepExecutor(String banner) {
        client = SshClient.setUpDefaultClient();
        if (banner != null) {
            CoreModuleProperties.CLIENT_IDENTIFICATION.set(client, banner);
        }
        // Si accetta qualsiasi chiave del server: il runner è l'ATTACCANTE e parla solo con bersagli
        // di laboratorio su una rete interna (allowed_targets). Le esche rigenerano le chiavi a ogni
        // reset, quindi un controllo "known_hosts" fallirebbe a ogni catena senza proteggere nulla.
        client.setServerKeyVerifier(AcceptAllServerKeyVerifier.INSTANCE);
        // Solo la password scritta nella catena. Senza queste righe la libreria offrirebbe al server le
        // chiavi di ~/.ssh e seguirebbe ~/.ssh/config, dove un "HostName" porta fuori da allowed_targets.
        client.setKeyIdentityProvider(KeyIdentityProvider.EMPTY_KEYS_PROVIDER);
        client.setHostConfigEntryResolver(HostConfigEntryResolver.EMPTY);
        client.setUserAuthFactories(List.of(UserAuthPasswordFactory.INSTANCE));
        client.start();
    }

    String execute(Step.Ssh step, Map<String, String> values) throws StepFailedException {
        Target t = Target.parse(step.target());
        String user = Template.render(step.user(), values);
        String command = Template.render(step.command(), values);
        String password = Template.render(step.password(), values);
        // il testo della catena, con ${nome}: tra i valori ci sono password trovate negli step prima
        LOG.info("[{}] {}@{}:{} $ {}", step.id(), step.user(), t.host(), t.port(), step.command());

        Duration timeout = Duration.ofSeconds(step.timeoutSeconds());
        Instant deadline = Instant.now().plus(timeout); // un solo tempo per tutto lo step
        try (ClientSession session = client.connect(user, t.host(), t.port())
                .verify(remaining(deadline)).getSession()) {
            session.addPasswordIdentity(password);
            session.auth().verify(remaining(deadline));
            return runCommand(session, command, timeout, deadline);
        } catch (IOException ex) {
            // MINA usa IOException (e sottoclassi) per rete, login e tempo scaduto
            throw new StepFailedException(describe(ex), ex);
        }
    }

    private static String runCommand(ClientSession session, String command, Duration timeout, Instant deadline)
            throws IOException, StepFailedException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        try (ChannelExec channel = session.createExecChannel(command)) {
            channel.setOut(out);
            channel.setErr(err);
            channel.open().verify(remaining(deadline));

            Set<ClientChannelEvent> events = channel.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), remaining(deadline));
            if (events.contains(ClientChannelEvent.TIMEOUT)) {
                throw new StepFailedException("tempo scaduto (" + timeout.toSeconds() + " s) durante il comando");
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
    public void close() {
        client.stop();
    }
}
