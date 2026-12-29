package it.poliba.decoy.sshproxy;

import java.io.BufferedWriter;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.apache.sshd.common.AttributeRepository.AttributeKey;
import org.apache.sshd.server.session.ServerSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * Eventi delle sessioni SSH in un file "JSON lines" (una riga = un evento), letto da Fluent Bit e
 * inviato al collettore (passo 8).
 *
 * <ul>
 *   <li>{@code ssh.connection.open}: il client si è presentato, prima di qualsiasi login;
 *   <li>{@code ssh.connection.close}: fine della connessione, con {@code reason} "chiusura" o
 *       "timeout" (login non completato in tempo). Con gli altri eventi copre tutti gli stati di RF24;
 *   <li>{@code ssh.heartbeat}: l'esca risponde; non è un'azione dell'attaccante ({@link TargetHeartbeat});
 *   <li>{@code ssh.auth.failed} / {@code ssh.auth.success}: tentativo di login, con lo username;
 *   <li>{@code ssh.session.open} / {@code ssh.session.close}: shell o comando, con il nome della
 *       registrazione .cast e, alla chiusura, il codice d'uscita;
 *   <li>{@code ssh.input} / {@code ssh.output} (RF31): durante la sessione, ogni riga digitata e
 *       l'output dell'esca, con un numero progressivo; li prepara {@link LiveTranscript}.
 * </ul>
 * Tutti gli eventi della stessa connessione hanno lo stesso {@code conn}. La password non viene
 * mai scritta. Jackson scrive i caratteri di controllo come \n, \u001b...: uno username o un
 * banner con un "a capo" non può creare righe (eventi) finte. I testi scelti dall'attaccante sono
 * tagliati a {@link #MAX_CHARS} caratteri (255 = lunghezza massima di un banner SSH, RFC 4253).
 * Il file sta FUORI dall'esca, sul volume del proxy: un attaccante root nell'esca non lo tocca.
 */
final class SessionEvents {

    static final int MAX_CHARS = 255;
    private static final Logger LOG = LoggerFactory.getLogger(SessionEvents.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AttributeKey<String> CONN_ID = new AttributeKey<>();

    private final Path file;
    private final Clock clock;

    SessionEvents(Path file, Clock clock) {
        this.file = file;
        this.clock = clock;
    }

    void connectionOpened(ServerSession s) {
        write("ssh.connection.open", s, null, Map.of());
    }

    void connectionClosed(ServerSession s, boolean timedOut) {
        write("ssh.connection.close", s, s.getUsername(), Map.of("reason", timedOut ? "timeout" : "chiusura"));
    }

    /** L'esca SSH risponde: il collettore la considera attiva finché riceve questo segnale. */
    void heartbeat() {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("ts", Instant.now(clock).toString());
        e.put("type", "ssh.heartbeat");
        append(e);
    }

    void authFailed(ServerSession s, String username, String reason) {
        write("ssh.auth.failed", s, username, Map.of("reason", reason));
    }

    void authSucceeded(ServerSession s, String username) {
        write("ssh.auth.success", s, username, Map.of());
    }

    void sessionOpened(ServerSession s, Path recording, String command, boolean pty) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("recording", recording.getFileName().toString());
        d.put("command", command == null ? null : limit(command));
        d.put("pty", pty);
        write("ssh.session.open", s, s.getUsername(), d);
    }

    void sessionClosed(ServerSession s, Path recording, int exitStatus) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("recording", recording.getFileName().toString());
        d.put("exit", exitStatus);
        write("ssh.session.close", s, s.getUsername(), d);
    }

    /**
     * Una riga digitata o un pezzo di output (RF31). Il testo NON è tagliato a {@link #MAX_CHARS}:
     * la lunghezza la limita già {@link LiveTranscript#CHUNK}.
     */
    void stream(ServerSession s, Path recording, String stream, long seq, String text) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("recording", recording.getFileName().toString());
        d.put("stream", stream);
        d.put("seq", seq);
        d.put("text", text);
        write("ssh." + stream, s, s.getUsername(), d);
    }

    /** Identificativo casuale della connessione, uguale per tutti i suoi eventi. */
    static String connectionId(ServerSession s) {
        return s.computeAttributeIfAbsent(CONN_ID, k -> "ssh-" + UUID.randomUUID());
    }

    private void write(String type, ServerSession s, String username, Map<String, ?> details) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("ts", Instant.now(clock).toString());
        e.put("type", type);
        e.put("conn", connectionId(s));
        e.put("src_ip", hostOf(s.getClientAddress()));
        e.put("client_version", limit(s.getClientVersion()));
        e.put("username", limit(username));
        e.put("details", details);
        append(e);
    }

    private synchronized void append(Map<String, Object> e) {
        try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            w.write(JSON.writeValueAsString(e));
            w.write('\n');
        } catch (IOException ex) {
            // un evento perso non deve far cadere il proxy: la registrazione .cast resta
            LOG.warn("evento non scritto: {}", ex.toString());
        }
    }

    private static String limit(String s) {
        return s == null || s.length() <= MAX_CHARS ? s : s.substring(0, MAX_CHARS);
    }

    static String hostOf(SocketAddress a) {
        return a instanceof InetSocketAddress i ? i.getAddress().getHostAddress() : String.valueOf(a);
    }
}
