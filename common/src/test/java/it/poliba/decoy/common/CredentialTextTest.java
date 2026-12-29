package it.poliba.decoy.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** RS17: una credenziale vera non si salva; un honeytoken resta leggibile. */
class CredentialTextTest {

    private static String hide(String text) {
        return CredentialText.hide(text, "Honey-1234"::equals);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "PGPASSWORD=Vera123 psql -h db | PGPASSWORD=[nascosto] psql -h db",
            "PGPASSWORD='Vera123' psql -h db | PGPASSWORD='[nascosto]' psql -h db",
            "export DB_PASSWD=\"Vera123\" | export DB_PASSWD=\"[nascosto]\"",
            "password = Vera123 | password = [nascosto]",
            "{\"password\": \"Vera123\"} | {\"password\": \"[nascosto]\"}",
            "mysqldump --password=Vera123 crm | mysqldump --password=[nascosto] crm",
            "mysql -u root -pVera123 crm | mysql -u root -p[nascosto] crm",
            "sshpass -p Vera123 ssh a@b | sshpass -p [nascosto] ssh a@b",
            "curl -s -u mario:Vera123 http://x/ | curl -s -u mario:[nascosto] http://x/",
            "git clone https://mario:Vera123@git/x | git clone https://mario:[nascosto]@git/x",
            "A_TOKEN=uno B_SECRET=due x | A_TOKEN=[nascosto] B_SECRET=[nascosto] x"})
    void credenzialeVeraNascosta(String text, String expected) {
        assertEquals(expected, hide(text));
    }

    @Test
    void testoPassatoASudoEChpasswd() {
        assertEquals("echo [nascosto] | sudo -S id", hide("echo Vera123 | sudo -S id"));
        assertEquals("echo '[nascosto]' | sudo -k -S id", hide("echo 'Vera123' | sudo -k -S id"));
        assertEquals("echo '[nascosto]' | chpasswd", hide("echo 'root:Vera123' | chpasswd"));
        assertEquals("echo ciao | sort", hide("echo ciao | sort"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "PGPASSWORD='Honey-1234' psql -h db", "DB_PASSWORD=Honey-1234", "https://deploy:Honey-1234@git/x",
            "cat /opt/backup/backup.conf", "grep -i password /etc/fstab", "PGPASSWORD=$P psql", "Password: ",
            "grep ^DB_PASSWORD= /opt/backup/backup.conf", "mkdir -p /tmp/x", "ssh -p 22 a@b",
            "http://intranet.local:80/x", "git log -p"})
    void ilRestoNonCambia(String text) {
        assertEquals(text, hide(text));
    }

    @Test
    void passwordCorrettaMentreSiScrive() {
        // Backspace digitato, e la sua eco: il terminale torna indietro e cancella
        assertEquals("DB_PASSWORD=[nascosto]\r", hide("DB_PASSWORD=Vex\u007fra123\r"));
        assertEquals("DB_PASSWORD=[nascosto]\r\n", hide("DB_PASSWORD=Vex\b\u001b[Kra123\r\n"));
        assertEquals("DB_PASSWORD=[nascosto]\r\n", hide("DB_PASSWORD=Vex\b \bra123\r\n"));
        assertEquals("DB_PASS\bSWORD=[nascosto]\r\n", hide("DB_PASS\bSWORD=Vera123\r\n"));
    }

    @Test
    void passwordSpezzataDallaFineDelloSchermoODaiColori() {
        assertEquals("DB_PASSWORD=[nascosto]\r\nfatto", hide("DB_PASSWORD=Vera \r123\r\nfatto"));
        assertEquals("DB_PASSWORD=\u001b[1m[nascosto]\r\n", hide("DB_PASSWORD=\u001b[1mVe\u001b[0mra123\r\n"));
    }

    @Test
    void rigaLungaSceltaDallAttaccante() {
        for (String s : List.of("passwd", "curl -u ", "a", "echo x ", "=password", "\u001b[", " \r")) {
            String text = s.repeat(100_000 / s.length());
            assertTimeoutPreemptively(Duration.ofSeconds(3), () -> hide(text), s);
        }
    }
}
