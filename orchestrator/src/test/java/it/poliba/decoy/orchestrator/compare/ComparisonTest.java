package it.poliba.decoy.orchestrator.compare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.poliba.decoy.orchestrator.chain.Chain;
import it.poliba.decoy.orchestrator.chain.Chain.ExpectedAlert;
import it.poliba.decoy.orchestrator.run.RunReport;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Le regole del confronto atteso/rilevato: solo dati, niente rete né database. */
class ComparisonTest {

    private static final String IP = "10.89.32.11";
    private static final ExpectedAlert LOGIN = new ExpectedAlert("T1078", "ssh");
    private static final ExpectedAlert FILE = new ExpectedAlert("T1552.001", "ssh");
    private static final ExpectedAlert DB = new ExpectedAlert("T1078", "db");

    private static Chain chain(ExpectedAlert... expected) {
        return new Chain("prova", "prova", List.of("h:22"), Map.of(), List.of(), new Chain.Expected(List.of(expected)));
    }

    private static RunReport run(String result) {
        return new RunReport("prova", "0123456789abcdef0123", "2026-12-28T10:00:00Z", "2026-12-28T10:00:05Z",
                result, result.equals(RunReport.DONE) ? null : "step 'uno': no", List.of());
    }

    private static Collected.Alarm alarm(String ip, ExpectedAlert... pairs) {
        return new Collected.Alarm("a-1", ip, "honeytoken_used", null, null, Arrays.stream(pairs)
                .map(p -> new Collected.Event("e", null, p.trap(), "x", ip, p.technique())).toList());
    }

    private static Collected collected(Collected.Alarm... alarms) {
        return new Collected(run(RunReport.DONE), IP, true, 4, List.of(alarms));
    }

    private static void assertRed(Verdict v, String problem) {
        assertEquals(Verdict.FAILED, v.result());
        assertTrue(v.problems().contains(problem), () -> "atteso «" + problem + "», trovati " + v.problems());
    }

    /** Una catena che imposta il client (RF21), con un solo evento rilevato. */
    private static Verdict withClient(String trap, String agent, String banner) {
        RunReport run = new RunReport("prova", "r", "a", "b", RunReport.DONE, null, List.of(),
                new RunReport.ClientIdentity("sqlmap/1.8", "libssh_0.10.6"));
        Collected.Event e = new Collected.Event("e", null, trap, "x", IP, "T1078", new Collected.Fingerprint(agent, banner));
        return Comparison.of(chain(new ExpectedAlert("T1078", trap)), new Collected(run, IP, true, 1,
                List.of(new Collected.Alarm("a", IP, "x", null, null, List.of(e)))));
    }

    @Test
    void userAgentEBannerImpostatiDevonoComparireNegliEventi() {
        assertEquals(Verdict.PASSED, withClient("web", "sqlmap/1.8", null).result());
        assertEquals(Verdict.PASSED, withClient("ssh", null, "SSH-2.0-libssh_0.10.6").result());
        assertRed(withClient("web", "curl/8", null), "User-Agent impostato «sqlmap/1.8», rilevato «curl/8»");
        assertRed(withClient("ssh", null, null), "banner SSH impostato «SSH-2.0-libssh_0.10.6», rilevato «null»");
    }

    @Test
    void coppieUgualiEUnAllarmeDalRunner() {
        Verdict v = Comparison.of(chain(LOGIN, FILE), collected(alarm(IP, FILE, LOGIN, LOGIN)));

        assertEquals(Verdict.PASSED, v.result(), () -> v.problems().toString());
        assertEquals(List.of(), v.problems());
        assertEquals(List.of(LOGIN, FILE), v.observed(), "ogni coppia una volta sola, in ordine");
    }

    @Test
    void unaCoppiaMancanteERossa() {
        Verdict v = Comparison.of(chain(LOGIN, FILE), collected(alarm(IP, LOGIN)));

        assertRed(v, "coppie attese e non rilevate: T1552.001/ssh");
        assertEquals(List.of(FILE), v.missing());
        assertEquals(List.of(), v.extra());
    }

    @Test
    void unaCoppiaInPiuERossa() {
        Verdict v = Comparison.of(chain(LOGIN), collected(alarm(IP, LOGIN, DB)));

        assertRed(v, "coppie rilevate e non attese: T1078/db");
        assertEquals(List.of(DB), v.extra());
        assertEquals(List.of(), v.missing());
    }

    /** Stessa tecnica su un'altra esca: sono due errori, non un successo. */
    @Test
    void laTecnicaGiustaSullEscaSbagliataNonBasta() {
        Verdict v = Comparison.of(chain(LOGIN), collected(alarm(IP, DB)));

        assertEquals(List.of(LOGIN), v.missing());
        assertEquals(List.of(DB), v.extra());
        assertEquals(Verdict.FAILED, v.result());
    }

    @Test
    void gliEventiSenzaTecnicaNonContano() {
        Collected.Alarm a = new Collected.Alarm("a", IP, "x", null, null, List.of(
                new Collected.Event("1", null, "ssh", "login_success", IP, "T1078"),
                new Collected.Event("2", null, "ssh", "ssh_session_state", IP, null)));

        assertEquals(Verdict.PASSED, Comparison.of(chain(LOGIN), collected(a)).result());
    }

    @Test
    void unAttaccoDeveAprireEsattamenteUnAllarme() {
        assertRed(Comparison.of(chain(LOGIN), collected()), "atteso 1 allarme, trovati 0");
        assertRed(Comparison.of(chain(LOGIN), collected(alarm(IP, LOGIN), alarm(IP, LOGIN))),
                "atteso 1 allarme, trovati 2");
    }

    @Test
    void lAllarmeDeveAvereLIndirizzoDelRunner() {
        assertRed(Comparison.of(chain(LOGIN), collected(alarm("10.89.32.200", LOGIN))),
                "allarme a-1 attribuito a 10.89.32.200 e non al runner 10.89.32.11");
    }

    @Test
    void laCatenaBenignaNonDeveAprireAllarmi() {
        assertEquals(Verdict.PASSED, Comparison.of(chain(), collected()).result());
        assertRed(Comparison.of(chain(), collected(alarm(IP))), "attesi 0 allarmi, trovati 1");
    }

    /** Zero allarmi perché non è arrivato niente non è una prova superata. */
    @Test
    void senzaEventiDalRunnerLaProvaNonVale() {
        Collected c = new Collected(run(RunReport.DONE), IP, true, 0, List.of());

        assertRed(Comparison.of(chain(), c), "nessun evento arrivato da 10.89.32.11: la prova non vale");
    }

    @Test
    void unaRaccoltaIncompletaERossa() {
        Collected c = new Collected(run(RunReport.DONE), IP, false, 3, List.of());

        assertRed(Comparison.of(chain(), c), "gli eventi non sono stati esaminati tutti in tempo");
    }

    @Test
    void unaCatenaFallitaOSenzaDatiERossa() {
        assertRed(Comparison.of(chain(), new Collected(run(RunReport.FAILED), IP, true, 3, List.of())),
                "catena non completata: step 'uno': no");
        assertRed(Comparison.of(chain(), new Collected(null, IP, true, 3, List.of())),
                "la catena non ha prodotto i dati dell'esecuzione");
    }

    @Test
    void iDatiDiUnAltroScenarioSonoRossi() {
        Chain other = new Chain("altra", "x", List.of("h:22"), Map.of(), List.of(), new Chain.Expected(List.of()));

        assertRed(Comparison.of(other, collected()), "i dati sono dello scenario prova, non di altra");
    }
}
