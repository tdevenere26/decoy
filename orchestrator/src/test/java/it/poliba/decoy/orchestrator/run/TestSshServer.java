package it.poliba.decoy.orchestrator.run;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ExitCallback;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;

/**
 * Un vero server SSH (MINA) dentro il test, su una porta libera di localhost. Accetta solo
 * admin/segreta e conosce tre comandi:
 *
 * <ul>
 *   <li>{@code cat notes} → stampa "vedi /opt/backup/backup.conf", codice 0;
 *   <li>{@code false} → stampa "permesso negato" su stderr, codice 1;
 *   <li>{@code sleep} → non termina mai (per provare il timeout).
 * </ul>
 */
final class TestSshServer implements AutoCloseable {

    static final String USER = "admin";
    static final String PASSWORD = "segreta";

    private final List<String> offeredKeys = new CopyOnWriteArrayList<>();
    private final Set<String> usersSeen = ConcurrentHashMap.newKeySet();
    private final SshServer server = SshServer.setUpDefaultServer();

    TestSshServer() throws IOException {
        server.setHost("127.0.0.1");
        server.setPort(0); // porta scelta dal sistema
        server.setKeyPairProvider(new SimpleGeneratorHostKeyProvider()); // chiave solo in memoria
        server.setPasswordAuthenticator((user, pass, session) -> {
            usersSeen.add(user);
            return USER.equals(user) && PASSWORD.equals(pass);
        });
        server.setPublickeyAuthenticator((user, key, session) -> {
            usersSeen.add(user);
            offeredKeys.add(KeyUtils.getFingerPrint(key));
            return false;
        });
        server.setCommandFactory((channel, command) -> new ScriptedCommand(command));
        server.start();
    }

    /** Impronte delle chiavi pubbliche che i client hanno provato a usare. */
    List<String> offeredKeys() {
        return List.copyOf(offeredKeys);
    }

    /** Nomi utente con cui i client hanno provato a entrare. */
    Set<String> usersSeen() {
        return Set.copyOf(usersSeen);
    }

    int port() {
        return server.getPort();
    }

    @Override
    public void close() throws IOException {
        server.stop(true);
    }

    private static final class ScriptedCommand implements Command {
        private final String command;
        private OutputStream out;
        private OutputStream err;
        private ExitCallback exit;

        ScriptedCommand(String command) {
            this.command = command;
        }

        @Override public void setInputStream(java.io.InputStream in) {}
        @Override public void setOutputStream(OutputStream out) { this.out = out; }
        @Override public void setErrorStream(OutputStream err) { this.err = err; }
        @Override public void setExitCallback(ExitCallback callback) { this.exit = callback; }
        @Override public void destroy(ChannelSession channel) {}

        @Override
        public void start(ChannelSession channel, Environment env) throws IOException {
            switch (command) {
                case "cat notes" -> finish(out, "TODO\n- vedi /opt/backup/backup.conf\n", 0);
                case "false" -> finish(err, "permesso negato\n", 1);
                case "sleep" -> { } // non chiama mai exit: il canale resta aperto
                default -> finish(err, "comando sconosciuto: " + command + "\n", 127);
            }
        }

        private void finish(OutputStream stream, String text, int code) throws IOException {
            stream.write(text.getBytes(StandardCharsets.UTF_8));
            stream.flush();
            exit.onExit(code);
        }
    }
}
