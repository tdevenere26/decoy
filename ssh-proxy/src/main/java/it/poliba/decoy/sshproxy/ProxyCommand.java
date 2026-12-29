package it.poliba.decoy.sshproxy;

import it.poliba.decoy.common.CredentialText;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Predicate;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.apache.sshd.client.channel.PtyCapableChannelSession;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ExitCallback;
import org.apache.sshd.server.Signal;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.session.ServerSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Un canale "shell" o "exec" dell'attaccante, inoltrato all'esca e registrato.
 *
 * <p>Flusso dei dati, con un thread virtuale per ogni freccia:
 *
 * <pre>
 * attaccante --in-->  [pump-in:  registra "i"] --> esca
 * attaccante <-out--  [pump-out: registra "o"] <-- esca (stdout)
 * attaccante <-err--  [pump-err: registra "o"] <-- esca (stderr)
 * </pre>
 *
 * <p>Nessuna copia avviene sui thread di rete di MINA: se l'attaccante smette di leggere, si
 * blocca solo il suo thread virtuale e le altre sessioni continuano (come con OpenSSH).
 *
 * <p>Si registra il flusso di byte, non i singoli comandi: con un terminale l'attaccante può usare
 * frecce, Tab e cancellazioni, quindi i "comandi" si ricostruiscono rileggendo il flusso.
 */
final class ProxyCommand implements Command {

    private static final Logger LOG = LoggerFactory.getLogger(ProxyCommand.class);
    /** Codice d'uscita se l'esca chiude senza comunicarne uno (come fa il client OpenSSH). */
    private static final int NO_EXIT_STATUS = 255;
    /** Tempo massimo per consegnare gli ultimi byte all'attaccante dopo la fine sull'esca. */
    private static final Duration DRAIN = Duration.ofSeconds(5);
    /** Un solo thread per tutte le sessioni: ogni mezzo secondo invia l'output raccolto (RF31). */
    private static final ScheduledExecutorService LIVE_TIMER =
            Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("live-flush").factory());

    private final Path recordingsDir;
    private final Duration timeout;
    private final String command; // null = shell interattiva
    private final SessionEvents events;
    private final Predicate<String> honeytoken;

    private InputStream in;
    private OutputStream out;
    private OutputStream err;
    private ExitCallback exitCallback;
    private volatile PtyCapableChannelSession targetChannel;
    private volatile AsciicastWriter recorder;
    private volatile LiveTranscript live;
    private volatile boolean destroyed;

    ProxyCommand(Path recordingsDir, Duration timeout, String command, SessionEvents events,
            Predicate<String> honeytoken) {
        this.recordingsDir = recordingsDir;
        this.timeout = timeout;
        this.command = command;
        this.events = events;
        this.honeytoken = honeytoken;
    }

    @Override public void setInputStream(InputStream in) { this.in = in; }
    @Override public void setOutputStream(OutputStream out) { this.out = out; }
    @Override public void setErrorStream(OutputStream err) { this.err = err; }
    @Override public void setExitCallback(ExitCallback callback) { this.exitCallback = callback; }

    @Override
    public void start(ChannelSession channel, Environment env) {
        // Il lavoro bloccante (aprire il canale sull'esca, attendere la fine) va in un thread
        // separato: start() è chiamato dal thread di rete di MINA e non deve bloccarlo.
        Thread.ofVirtual().name("proxy-" + channel.getChannelId()).start(() -> run(channel, env));
    }

    private void run(ChannelSession channel, Environment env) {
        ServerSession session = channel.getServerSession();
        ClientSession target = session.getAttribute(TargetAuthenticator.TARGET_SESSION);
        if (target == null || !target.isOpen()) {
            finish(NO_EXIT_STATUS);
            return;
        }
        // l'ascoltatore va registrato PRIMA di leggere le dimensioni: un ridimensionamento che
        // arriva mentre apriamo il canale non deve andare perso (vedi riallineamento sotto)
        env.addSignalListener((c, s) -> resize(env), Signal.WINCH);
        Map<String, String> vars = env.getEnv();
        boolean pty = vars.containsKey(Environment.ENV_COLUMNS);
        int cols = positiveOr(vars.get(Environment.ENV_COLUMNS), 80);
        int rows = positiveOr(vars.get(Environment.ENV_LINES), 24);
        String term = blankToNull(vars.get(Environment.ENV_TERM));
        try {
            UUID sessionId = UUID.randomUUID();
            Path recording = recordingsDir.resolve(sessionId + ".cast");
            live = new LiveTranscript(
                    (stream, seq, text) -> events.stream(session, recording, stream, seq, text), LIVE_TIMER,
                    honeytoken);
            recorder = AsciicastWriter.create(recordingsDir,
                    new SessionMetadata(sessionId, session.getUsername(),
                            hostOf(session.getClientAddress()), Instant.now().getEpochSecond(),
                            cols, rows, term, command),
                    System::nanoTime, live, honeytoken);
            events.sessionOpened(session, recorder.file(),
                    command == null ? null : CredentialText.hide(command, honeytoken), pty);

            PtyCapableChannelSession ch = command == null
                    ? target.createShellChannel()
                    : target.createExecChannel(command);
            ch.setUsePty(pty);
            if (pty) {
                ch.setPtyType(term == null ? "xterm" : term);
                ch.setPtyColumns(cols);
                ch.setPtyLines(rows);
                ch.setPtyModes(env.getPtyModes());
            }
            // Nessun setOut/setErr: si leggono gli stream "invertiti" dai nostri thread.
            targetChannel = ch;
            if (destroyed) { // l'attaccante ha chiuso mentre preparavamo il canale
                ch.close(true);
                finish(NO_EXIT_STATUS);
                return;
            }
            ch.open().verify(timeout);
            if (pty && (positiveOr(vars.get(Environment.ENV_COLUMNS), 80) != cols
                    || positiveOr(vars.get(Environment.ENV_LINES), 24) != rows)) {
                resize(env); // ridimensionato durante l'apertura
            }
            Thread outPump = Thread.ofVirtual().name("pump-out-" + channel.getChannelId())
                    .start(() -> pumpOutput(ch.getInvertedOut(), out, false));
            Thread errPump = Thread.ofVirtual().name("pump-err-" + channel.getChannelId())
                    .start(() -> pumpOutput(ch.getInvertedErr(), err, true));
            Thread.ofVirtual().name("pump-in-" + channel.getChannelId())
                    .start(() -> pumpInput(ch.getInvertedIn()));

            ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), 0L);
            // prima di chiudere il canale dell'attaccante, gli si consegnano gli ultimi byte
            outPump.join(DRAIN);
            errPump.join(DRAIN);
            Integer status = ch.getExitStatus();
            LOG.info("sessione-chiusa file={} exit={}", recorder.file().getFileName(), status);
            int exit = status == null ? NO_EXIT_STATUS : status;
            closeLive(); // gli ultimi input/output arrivano prima della chiusura
            events.sessionClosed(session, recorder.file(), exit);
            finish(exit);
        } catch (IOException | RuntimeException e) {
            LOG.warn("errore-sessione: {}", e.toString());
            if (recorder != null) {
                closeLive();
                events.sessionClosed(session, recorder.file(), NO_EXIT_STATUS);
            }
            finish(NO_EXIT_STATUS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            finish(NO_EXIT_STATUS);
        }
    }

    /** Copia quello che digita l'attaccante verso l'esca, registrandolo. */
    private void pumpInput(OutputStream toTarget) {
        byte[] buf = new byte[8192];
        try (toTarget) {
            int n;
            while ((n = in.read(buf)) != -1) {
                recorder.input(buf, 0, n);
                toTarget.write(buf, 0, n);
                toTarget.flush();
            }
            // fine input dell'attaccante (Ctrl-D o fine file): chiudere toTarget invia EOF all'esca
        } catch (IOException e) {
            LOG.debug("pump-in terminato: {}", e.toString());
        }
    }

    /** Copia l'output dell'esca verso l'attaccante: prima si registra, poi si consegna. */
    private void pumpOutput(InputStream fromTarget, OutputStream toAttacker, boolean stderr) {
        byte[] buf = new byte[8192];
        try (fromTarget) {
            int n;
            while ((n = fromTarget.read(buf)) != -1) {
                if (stderr) {
                    recorder.error(buf, 0, n);
                } else {
                    recorder.output(buf, 0, n);
                }
                toAttacker.write(buf, 0, n);
                toAttacker.flush();
            }
        } catch (IOException e) {
            LOG.debug("pump-{} terminato: {}", stderr ? "err" : "out", e.toString());
        }
    }

    private void resize(Environment env) {
        PtyCapableChannelSession ch = targetChannel;
        AsciicastWriter r = recorder;
        if (ch == null || r == null || !ch.isOpen()) {
            return; // canale non ancora aperto: ci pensa il riallineamento dopo open()
        }
        int cols = positiveOr(env.getEnv().get(Environment.ENV_COLUMNS), 80);
        int rows = positiveOr(env.getEnv().get(Environment.ENV_LINES), 24);
        try {
            ch.sendWindowChange(cols, rows);
            r.resize(cols, rows);
        } catch (IOException e) {
            LOG.debug("resize non inoltrato: {}", e.toString());
        }
    }

    private synchronized void finish(int status) {
        closeRecorder();
        if (exitCallback != null) {
            ExitCallback cb = exitCallback;
            exitCallback = null; // onExit una volta sola
            cb.onExit(status);
        }
    }

    @Override
    public void destroy(ChannelSession channel) {
        destroyed = true;
        PtyCapableChannelSession ch = targetChannel;
        if (ch != null) {
            ch.close(true);
        }
        closeRecorder();
    }

    private void closeLive() {
        LiveTranscript l = live;
        if (l != null) {
            l.close();
        }
    }

    private void closeRecorder() {
        closeLive();
        AsciicastWriter r = recorder;
        if (r != null) {
            try {
                r.close();
            } catch (IOException e) {
                LOG.warn("chiusura registrazione: {}", e.toString());
            }
        }
    }

    /**
     * Dimensione del terminale dichiarata dal client; se manca, non è un numero o è 0 (succede con
     * "ssh -tt" senza un terminale vero) si usa il valore standard 80x24.
     */
    private static int positiveOr(String v, int def) {
        try {
            int n = v == null ? def : Integer.parseInt(v.trim());
            return n > 0 ? n : def;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String hostOf(SocketAddress a) {
        return a instanceof InetSocketAddress i ? i.getAddress().getHostAddress() : String.valueOf(a);
    }
}
