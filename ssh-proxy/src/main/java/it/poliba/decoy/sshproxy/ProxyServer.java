package it.poliba.decoy.sshproxy;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.keyverifier.AcceptAllServerKeyVerifier;
import org.apache.sshd.core.CoreModuleProperties;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.forward.RejectAllForwardingFilter;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;

/** Costruisce il server SSH del proxy e il client che usa per parlare con l'esca. */
final class ProxyServer {

    private ProxyServer() {}

    /**
     * Client verso l'esca. Accetta qualsiasi chiave dell'esca: l'esca viene ricreata dopo ogni
     * catena e cambia chiave, e la connessione avviene solo dentro la rete Docker interna.
     */
    static SshClient createTargetClient() {
        SshClient client = SshClient.setUpDefaultClient();
        client.setServerKeyVerifier(AcceptAllServerKeyVerifier.INSTANCE);
        CoreModuleProperties.IDLE_TIMEOUT.set(client, Duration.ZERO);
        return client;
    }

    static SshServer create(ProxyConfig config, SshClient targetClient) {
        SshServer server = SshServer.setUpDefaultServer();
        server.setPort(config.listenPort());
        server.setKeyPairProvider(new SimpleGeneratorHostKeyProvider(config.hostKeyFile()));
        CoreModuleProperties.SERVER_IDENTIFICATION.set(server, config.serverIdentification());
        // OpenSSH non chiude mai una sessione solo perché è inattiva; MINA di default lo fa dopo
        // 10 minuti, con un messaggio d'errore che rivelerebbe il proxy. Zero = nessun limite.
        CoreModuleProperties.IDLE_TIMEOUT.set(server, Duration.ZERO);

        // Autenticazione: solo password, verificata sull'esca, esattamente come l'esca
        // (sshd_config: KbdInteractiveAuthentication no, PubkeyAuthentication no).
        SessionEvents events = new SessionEvents(config.eventsFile(), Clock.systemUTC());
        server.addSessionListener(new ConnectionStates(events));
        server.setPasswordAuthenticator(new TargetAuthenticator(targetClient, config, events));
        server.setKeyboardInteractiveAuthenticator(null);
        server.setPublickeyAuthenticator(null);

        // Shell e comandi exec vengono inoltrati e registrati.
        server.setShellFactory(channel ->
                new ProxyCommand(config.recordingsDir(), config.connectTimeout(), null, events, config.honeytokens()));
        server.setCommandFactory((channel, cmd) ->
                new ProxyCommand(config.recordingsDir(), config.connectTimeout(), cmd, events, config.honeytokens()));

        // SICUREZZA: il proxy sta su due reti. Qualsiasi forwarding (porte, agent, X11) o
        // subsystem (sftp) aprirebbe un passaggio non registrato o verso la rete di gestione.
        server.setForwardingFilter(RejectAllForwardingFilter.INSTANCE);
        server.setAgentFactory(null);
        server.setSubsystemFactories(List.of());
        return server;
    }
}
