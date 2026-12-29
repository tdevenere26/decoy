package it.poliba.decoy.sshproxy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Segnale di vita dell'esca SSH (RF12): a intervalli regolari il proxy controlla che l'esca si
 * presenti come server SSH e, se lo fa, scrive {@code ssh.heartbeat}. L'esca non ne sa nulla: è il
 * proxy a cercarla, sulla rete che già condividono. Se l'esca è ferma il segnale smette.
 */
final class TargetHeartbeat {

    static final Duration EVERY = Duration.ofSeconds(30);

    private final ProxyConfig config;
    private final SessionEvents events;

    TargetHeartbeat(ProxyConfig config, SessionEvents events) {
        this.config = config;
        this.events = events;
    }

    void start() {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
                r -> Thread.ofPlatform().daemon().name("heartbeat").unstarted(r));
        timer.scheduleWithFixedDelay(this::beat, 1, EVERY.toSeconds(), TimeUnit.SECONDS);
    }

    /** true se l'esca ha risposto e il segnale è stato scritto. */
    boolean beat() {
        int timeout = (int) config.connectTimeout().toMillis();
        // In chiaro per forza: legge solo la riga di presentazione, che SSH manda prima di cifrare. Non
        // invia niente e non passa credenziali.
        // nosemgrep: java.lang.security.audit.crypto.unencrypted-socket.unencrypted-socket
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(config.targetHost(), config.targetPort()), timeout);
            s.setSoTimeout(timeout);
            if (!new String(s.getInputStream().readNBytes(4)).equals("SSH-")) {
                return false;
            }
        } catch (IOException | RuntimeException e) {
            return false; // esca spenta o in riavvio: nessun segnale, se ne accorge il collettore
        }
        events.heartbeat();
        return true;
    }
}
