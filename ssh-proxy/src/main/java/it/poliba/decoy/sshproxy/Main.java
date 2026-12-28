package it.poliba.decoy.sshproxy;

import java.nio.file.Files;
import java.security.Security;
import java.time.Clock;
import java.util.concurrent.CountDownLatch;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.server.SshServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Avvio del proxy: legge la configurazione, avvia client e server, resta in ascolto. */
public final class Main {

    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    private Main() {}

    /**
     * Java ricorda per 10 secondi anche i nomi che NON ha trovato. L'esca viene ricreata dopo ogni
     * attacco: chi la cerca in quell'istante (un attaccante o {@link TargetHeartbeat}) la renderebbe
     * irraggiungibile per tutti quando è già tornata. Va impostato prima di usare la rete.
     */
    static void forgetMissingHosts() {
        Security.setProperty("networkaddress.cache.negative.ttl", "0");
    }

    public static void main(String[] args) throws Exception {
        forgetMissingHosts();
        ProxyConfig config = ProxyConfig.fromEnv(System.getenv());
        Files.createDirectories(config.recordingsDir());
        Files.createDirectories(config.hostKeyFile().getParent());

        SshClient client = ProxyServer.createTargetClient();
        client.start();
        SshServer server = ProxyServer.create(config, client);
        server.start();
        LOG.info("ssh-proxy in ascolto su {} -> {}:{}, registrazioni in {}",
                server.getPort(), config.targetHost(), config.targetPort(), config.recordingsDir());

        new RecordingRetention(config.recordingsDir(), config.recordingsRetention(), Clock.systemUTC()).start();

        new TargetHeartbeat(config, new SessionEvents(config.eventsFile(), Clock.systemUTC())).start();

        CountDownLatch stop = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                server.stop(true);
                client.stop();
            } catch (Exception e) {
                LOG.warn("arresto: {}", e.toString());
            }
            stop.countDown();
        }));
        stop.await();
    }
}
