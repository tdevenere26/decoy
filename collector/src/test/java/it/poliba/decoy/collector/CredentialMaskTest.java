package it.poliba.decoy.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** RS17: una credenziale vera digitata in un comando non si salva; un honeytoken resta leggibile. */
class CredentialMaskTest {

    private static String hide(String text) {
        return CredentialMask.hide(text, "Honey-1234"::equals);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "PGPASSWORD=Vera123 psql -h db | PGPASSWORD=[nascosto] psql -h db",
            "PGPASSWORD='Vera123' psql -h db | PGPASSWORD='[nascosto]' psql -h db",
            "export DB_PASSWD=\"Vera123\" | export DB_PASSWD=\"[nascosto]\"",
            "mysqldump --password=Vera123 crm | mysqldump --password=[nascosto] crm",
            "mysql -u root -pVera123 crm | mysql -u root -p[nascosto] crm",
            "sshpass -p Vera123 ssh a@b | sshpass -p [nascosto] ssh a@b",
            "curl -s -u mario:Vera123 http://x/ | curl -s -u mario:[nascosto] http://x/",
            "git clone https://mario:Vera123@git/x | git clone https://mario:[nascosto]@git/x",
            "A_TOKEN=uno B_SECRET=due x | A_TOKEN=[nascosto] B_SECRET=[nascosto] x"})
    void credenzialeVeraNascosta(String text, String expected) {
        assertEquals(expected, hide(text));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "PGPASSWORD='Honey-1234' psql -h db", "DB_PASSWORD=Honey-1234", "https://deploy:Honey-1234@git/x",
            "cat /opt/backup/backup.conf", "grep -i password /etc/fstab", "PGPASSWORD=$P psql", "Password: ",
            "grep ^DB_PASSWORD= /opt/backup/backup.conf", "mkdir -p /tmp/x", "ssh -p 22 a@b", "http://intranet.local:80/x", "git log -p"})
    void ilRestoNonCambia(String text) {
        assertEquals(text, hide(text));
    }
}
