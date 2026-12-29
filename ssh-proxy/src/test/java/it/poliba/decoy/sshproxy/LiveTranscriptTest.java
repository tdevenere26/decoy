package it.poliba.decoy.sshproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.Test;

class LiveTranscriptTest {

    record Ev(String stream, long seq, String text) { }

    private final List<Ev> ev = new ArrayList<>();
    private final LiveTranscript t = new LiveTranscript((s, n, x) -> ev.add(new Ev(s, n, x)), null, "Honey-1234"::equals);

    @Test
    void comandoEOutputInOrdineConNumeriProgressivi() {
        t.output("admin@srv:~$ ");
        t.input("cat /etc/hostname\r");
        t.output("srv-backup-01\r\nadmin@srv:~$ ");
        t.close();
        assertEquals(List.of(
                new Ev("output", 1, "admin@srv:~$ "),
                new Ev("input", 2, "cat /etc/hostname"),
                new Ev("output", 3, "srv-backup-01\r\nadmin@srv:~$ ")), ev);
    }

    @Test
    void tastiDiModificaApplicatiEFrecceScartate() {
        t.input("lx\u007fs -la\u001b[D\u001b[C\u001bOA\r");
        t.input("rm -rf /\u0003");   // Ctrl-C: riga annullata
        t.input("vecchia\u0015id\n"); // Ctrl-U: riga cancellata
        assertEquals(List.of(new Ev("input", 1, "ls -la"), new Ev("input", 2, "id")), ev);
    }

    @Test
    void rigaDopoRichiestaDiPasswordNascosta() {
        t.input("sudo -l\r");
        t.output("\r\n[sudo] password for admin: ");
        t.input("Segreta-123\r");
        t.output("\r\nSorry, try again.\r\n\u001b[1mPassword:\u001b[0m ");
        t.input("\r"); // anche una password vuota resta nascosta
        t.output("\r\nadmin@srv:~$ ");
        t.input("echo password cambiata\r"); // "password" nel comando, non nel prompt: visibile
        t.close();
        List<String> inputs = ev.stream().filter(e -> e.stream().equals("input")).map(Ev::text).toList();
        assertEquals(List.of("sudo -l", LiveTranscript.MASK, LiveTranscript.MASK, "echo password cambiata"), inputs);
        assertTrue(ev.stream().noneMatch(e -> e.text().contains("Segreta-123")), ev.toString());
    }

    @Test
    void outputLungoDivisoInPezziSenzaPerdereNulla() {
        String big = "x".repeat(LiveTranscript.CHUNK * 2 + 7);
        t.output(big);
        t.close();
        assertEquals(3, ev.size());
        assertEquals(big, ev.stream().map(Ev::text).reduce("", String::concat));
        assertTrue(ev.stream().allMatch(e -> e.text().length() <= LiveTranscript.CHUNK));
    }

    @Test
    void rigaSenzaInvioArrivaAllaChiusuraENienteDopo() {
        t.input("wget http://x/y.sh");
        t.close();
        t.output("tardi");
        t.input("ancora\r");
        assertEquals(List.of(new Ev("input", 1, "wget http://x/y.sh")), ev);
    }

    @Test
    void ilTimerInviaLOutputSenzaAspettareIlComandoSuccessivo() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        List<Ev> live = new java.util.concurrent.CopyOnWriteArrayList<>();
        try {
            LiveTranscript lt = new LiveTranscript((s, n, x) -> live.add(new Ev(s, n, x)), timer, Honeytokens.NONE);
            lt.output("download in corso...\n");
            for (int i = 0; i < 40 && live.isEmpty(); i++) {
                Thread.sleep(100);
            }
            assertEquals(List.of(new Ev("output", 1, "download in corso...\n")), live);
            lt.close();
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    void credenzialeNascostaNelComandoENellaSuaEco() {
        t.output("admin@srv:~$ ");
        for (char c : "PGPASSWORD=Vera123 psql".toCharArray()) {
            t.input(String.valueOf(c));
            t.output(String.valueOf(c));
        }
        t.input("\r");
        t.output("\r\nDB_PASSWORD=Honey-1234\r\n");
        t.close();
        assertEquals(List.of(
                new Ev("output", 1, "admin@srv:~$ "),
                new Ev("input", 2, "PGPASSWORD=[nascosto] psql"),
                new Ev("output", 3, "PGPASSWORD=[nascosto] psql\r\nDB_PASSWORD=Honey-1234\r\n")), ev);
    }

    @Test
    void passwordACavalloDiDuePezziDiOutput() {
        t.output("x".repeat(LiveTranscript.CHUNK - 16) + " DB_PASSWORD=Vera123 fine\n");
        t.close();
        assertTrue(ev.stream().noneMatch(e -> e.text().contains("era") || e.text().contains("123")), ev.toString());
        assertTrue(ev.getLast().text().endsWith(" fine\n"));
    }

    @Test
    void laRigaApertaNonParteConIlTimer() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        List<Ev> live = new java.util.concurrent.CopyOnWriteArrayList<>();
        try {
            LiveTranscript lt = new LiveTranscript((s, n, x) -> live.add(new Ev(s, n, x)), timer, Honeytokens.NONE);
            lt.output("fatto\nDB_PASSWORD=Ve");
            Thread.sleep(3 * LiveTranscript.FLUSH_MILLIS);
            lt.output("ra123\n");
            lt.close();
            assertEquals(List.of(new Ev("output", 1, "fatto\n"), new Ev("output", 2, "DB_PASSWORD=[nascosto]\n")), live);
        } finally {
            timer.shutdownNow();
        }
    }
}
