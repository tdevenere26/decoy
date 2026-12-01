package it.poliba.decoy.orchestrator.run;

import java.time.Duration;

/** Uno step SSH con le variabili già sostituite: è tutto ciò che serve per eseguirlo. */
public record SshCommand(String host, int port, String user, String password, String command, Duration timeout) {

    /** "srv-backup-01:22" -> host e porta. Il formato è già garantito dallo schema. */
    static SshCommand of(String target, String user, String password, String command, Duration timeout) {
        int colon = target.lastIndexOf(':');
        return new SshCommand(target.substring(0, colon), Integer.parseInt(target.substring(colon + 1)),
                user, password, command, timeout);
    }

    /** Mai la password nei log o nei messaggi d'errore. */
    @Override
    public String toString() {
        return user + "@" + host + ":" + port + " $ " + command;
    }
}
