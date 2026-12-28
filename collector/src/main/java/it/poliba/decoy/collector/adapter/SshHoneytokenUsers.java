package it.poliba.decoy.collector.adapter;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Account dell'esca SSH la cui password è un honeytoken (RF4): utente -> honeytoken
 * ("svc-backup" -> "HT-04"), da application.properties (decoy.collector.ssh.honeytoken-users).
 * Solo chi ha trovato il token conosce quella password, quindi un login riuscito con quell'utente
 * è un uso del token.
 */
@Component
@ConfigurationProperties("decoy.collector.ssh")
public class SshHoneytokenUsers {

    private Map<String, String> honeytokenUsers = Map.of();

    public Map<String, String> getHoneytokenUsers() {
        return honeytokenUsers;
    }

    public void setHoneytokenUsers(Map<String, String> honeytokenUsers) {
        this.honeytokenUsers = honeytokenUsers == null ? Map.of() : Map.copyOf(honeytokenUsers);
    }
}
