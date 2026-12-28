package it.poliba.decoy.sshproxy;

import java.util.List;
import org.apache.sshd.common.AttributeRepository.AttributeKey;
import org.apache.sshd.common.session.Session;
import org.apache.sshd.common.session.SessionListener;
import org.apache.sshd.common.session.helpers.TimeoutIndicator.TimeoutStatus;
import org.apache.sshd.server.session.ServerSession;

/**
 * Inizio e fine di ogni connessione SSH (RF24). La connessione conta da quando il client si presenta
 * con il suo banner: chi apre solo la porta e la richiude non ha ancora iniziato una sessione SSH.
 */
final class ConnectionStates implements SessionListener {

    private static final AttributeKey<Boolean> OPENED = new AttributeKey<>();

    private final SessionEvents events;

    ConnectionStates(SessionEvents events) {
        this.events = events;
    }

    @Override
    public void sessionPeerIdentificationReceived(Session session, String version, List<String> extraLines) {
        if (session instanceof ServerSession s && s.setAttribute(OPENED, true) == null) {
            events.connectionOpened(s);
        }
    }

    @Override
    public void sessionClosed(Session session) {
        if (session instanceof ServerSession s && s.getAttribute(OPENED) != null) {
            events.connectionClosed(s, s.getTimeoutStatus().getStatus() != TimeoutStatus.NoTimeout);
        }
    }
}
