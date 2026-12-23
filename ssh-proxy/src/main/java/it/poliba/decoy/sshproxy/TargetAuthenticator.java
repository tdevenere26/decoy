package it.poliba.decoy.sshproxy;

import java.io.IOException;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.future.AuthFuture;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.AttributeRepository.AttributeKey;
import org.apache.sshd.server.auth.AsyncAuthException;
import org.apache.sshd.server.auth.password.PasswordAuthenticator;
import org.apache.sshd.server.session.ServerSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Decide se l'attaccante può entrare provando le stesse credenziali sull'esca vera.
 *
 * <p>Il proxy non conosce le password: se OpenSSH dell'esca accetta username e password, il login
 * riesce anche sul proxy e la sessione verso l'esca viene conservata per i canali successivi. Così
 * le regole di accesso sono una sola (quelle dell'esca) e i tentativi falliti vengono comunque
 * visti dal proxy.
 */
final class TargetAuthenticator implements PasswordAuthenticator {

    /** Dove la sessione dell'attaccante tiene la propria sessione verso l'esca. */
    static final AttributeKey<ClientSession> TARGET_SESSION = new AttributeKey<>();

    private static final Logger LOG = LoggerFactory.getLogger(TargetAuthenticator.class);

    private final SshClient client;
    private final ProxyConfig config;
    private final SessionEvents events;

    TargetAuthenticator(SshClient client, ProxyConfig config, SessionEvents events) {
        this.client = client;
        this.config = config;
        this.events = events;
    }

    /**
     * La verifica sull'esca può durare secondi (OpenSSH rallenta le password sbagliate). Per non
     * bloccare i thread di rete del proxy, la risposta viene data più tardi: si lancia
     * {@link AsyncAuthException} e la si completa da un thread virtuale.
     */
    @Override
    public boolean authenticate(String username, String password, ServerSession session) {
        AsyncAuthException pending = new AsyncAuthException();
        Thread.ofVirtual().name("auth").start(
                () -> pending.setAuthed(verifyOnTarget(username, password, session)));
        throw pending;
    }

    private boolean verifyOnTarget(String username, String password, ServerSession session) {
        String from = String.valueOf(session.getClientAddress());
        ClientSession target = null;
        String reason;
        try {
            target = client.connect(username, config.targetHost(), config.targetPort())
                    .verify(config.connectTimeout())
                    .getSession();
            target.addPasswordIdentity(password);
            AuthFuture auth = target.auth();
            if (!auth.await(config.connectTimeout())) {
                reason = "timeout-esca";
            } else if (auth.isSuccess()) {
                return bind(session, target, username, from);
            } else {
                reason = "credenziali-errate";
            }
        } catch (IOException | RuntimeException e) {
            reason = "esca-non-raggiungibile:" + e.getClass().getSimpleName();
        }
        close(target);
        // la password NON va nel log: il mascheramento delle credenziali è compito del collettore
        LOG.info("login-fallito user={} from={} motivo={}", LogSafe.of(username), from, reason);
        events.authFailed(session, username, reason);
        return false;
    }

    private boolean bind(ServerSession session, ClientSession target, String username, String from) {
        if (!session.isOpen()) { // l'attaccante se n'è andato mentre verificavamo
            close(target);
            return false;
        }
        ClientSession previous = session.setAttribute(TARGET_SESSION, target);
        close(previous);
        session.addCloseFutureListener(f -> close(target));
        LOG.info("login-riuscito user={} from={}", LogSafe.of(username), from);
        events.authSucceeded(session, username);
        return true;
    }

    private static void close(ClientSession s) {
        if (s != null) {
            s.close(true);
        }
    }
}
