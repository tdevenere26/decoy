package it.poliba.decoy.sshproxy;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ExitCallback;
import java.time.Duration;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.auth.AsyncAuthException;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;

/**
 * Finto bersaglio SSH per i test, al posto dell'esca OpenSSH vera.
 *
 * <p>Utente "admin", password "s3cret". Comandi exec: "echo X" stampa X, "exit N" esce con N,
 * "flood" scrive dati senza sosta. La shell interattiva ripete ogni riga ricevuta preceduta da "> "
 * ed esce con "exit"; "sudo" chiede una password (come sudo vero) e risponde "Sorry". Una password sbagliata può essere rifiutata in ritardo (come fa OpenSSH),
 * senza bloccare i thread di rete del finto bersaglio.
 */
final class FakeTarget implements AutoCloseable {

    static final String USER = "admin";
    static final String PASSWORD = "s3cret";

    private final SshServer server;

    FakeTarget() throws IOException {
        this(Duration.ZERO);
    }

    FakeTarget(Duration wrongPasswordDelay) throws IOException {
        server = SshServer.setUpDefaultServer();
        server.setPort(0);
        server.setHost("127.0.0.1");
        server.setKeyPairProvider(new SimpleGeneratorHostKeyProvider());
        server.setPasswordAuthenticator((u, p, s) -> {
            boolean ok = USER.equals(u) && PASSWORD.equals(p);
            if (ok || wrongPasswordDelay.isZero()) {
                return ok;
            }
            AsyncAuthException later = new AsyncAuthException();
            Thread.ofVirtual().start(() -> {
                try {
                    Thread.sleep(wrongPasswordDelay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                later.setAuthed(false);
            });
            throw later;
        });
        server.setShellFactory(channel -> new Scripted(null));
        server.setCommandFactory((channel, command) -> new Scripted(command));
        server.start();
    }

    int port() {
        return server.getPort();
    }

    @Override
    public void close() throws IOException {
        server.stop(true);
    }

    private static final class Scripted implements Command {
        private final String command;
        private InputStream in;
        private OutputStream out;
        private ExitCallback exit;

        Scripted(String command) {
            this.command = command;
        }

        @Override public void setInputStream(InputStream in) { this.in = in; }
        @Override public void setOutputStream(OutputStream out) { this.out = out; }
        @Override public void setErrorStream(OutputStream err) { }
        @Override public void setExitCallback(ExitCallback callback) { this.exit = callback; }
        @Override public void destroy(ChannelSession channel) { }

        @Override
        public void start(ChannelSession channel, Environment env) {
            Thread.ofVirtual().start(() -> {
                try {
                    if (command != null) {
                        runExec();
                    } else {
                        runShell();
                    }
                } catch (IOException e) {
                    exit.onExit(1, e.getMessage());
                }
            });
        }

        private void runExec() throws IOException {
            if (command.equals("flood")) {
                byte[] chunk = new byte[32 * 1024];
                java.util.Arrays.fill(chunk, (byte) 'A');
                try {
                    while (true) {
                        out.write(chunk);
                        out.flush();
                    }
                } catch (IOException e) {
                    exit.onExit(0);
                }
            } else if (command.startsWith("echo ")) {
                write(command.substring(5) + "\n");
                exit.onExit(0);
            } else if (command.startsWith("exit ")) {
                exit.onExit(Integer.parseInt(command.substring(5).trim()));
            } else {
                exit.onExit(127);
            }
        }

        private void runShell() throws IOException {
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                if (line.equals("exit")) {
                    break;
                }
                if (line.equals("sudo")) {
                    write("[sudo] password for admin: ");
                    r.readLine();
                    write("\nSorry, try again.\n");
                    continue;
                }
                write("> " + line + "\n");
            }
            exit.onExit(0);
        }

        private void write(String s) throws IOException {
            out.write(s.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }
}
