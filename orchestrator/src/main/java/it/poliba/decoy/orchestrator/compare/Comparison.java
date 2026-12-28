package it.poliba.decoy.orchestrator.compare;

import it.poliba.decoy.orchestrator.chain.Chain;
import it.poliba.decoy.orchestrator.chain.Chain.ExpectedAlert;
import it.poliba.decoy.orchestrator.run.RunReport;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Il confronto atteso/rilevato (RF14, RF15).
 *
 * <p>Si confrontano le coppie (tecnica, tipo di esca) degli eventi negli allarmi dell'esecuzione con
 * {@code expected.alerts}: devono essere le stesse, né una in meno né una in più. Un attacco deve
 * aprire un solo allarme, attribuito all'indirizzo del runner; la catena benigna nessuno.
 *
 * <p>Una prova che non ha visto niente non è superata: se non è arrivato nemmeno un evento dal
 * runner, "zero allarmi" vuol dire solo che la raccolta non funziona.
 */
public final class Comparison {

    private static final Comparator<ExpectedAlert> ORDER =
            Comparator.comparing(ExpectedAlert::technique).thenComparing(ExpectedAlert::trap);

    private Comparison() {}

    public static Verdict of(Chain chain, Collected data) {
        List<Collected.Alarm> alarms = data.alarms();
        Set<ExpectedAlert> expected = sorted(chain.expected().alerts());
        Set<ExpectedAlert> observed = sorted(alarms.stream()
                .flatMap(a -> a.events().stream())
                .filter(e -> e.technique() != null)
                .map(e -> new ExpectedAlert(e.technique(), e.trapType()))
                .toList());
        Set<ExpectedAlert> missing = minus(expected, observed);
        Set<ExpectedAlert> extra = minus(observed, expected);

        List<String> problems = new ArrayList<>(executionProblems(chain, data));
        if (!missing.isEmpty()) {
            problems.add("coppie attese e non rilevate: " + text(missing));
        }
        if (!extra.isEmpty()) {
            problems.add("coppie rilevate e non attese: " + text(extra));
        }
        if (expected.isEmpty() && !alarms.isEmpty()) {
            problems.add("attesi 0 allarmi, trovati " + alarms.size());
        }
        if (!expected.isEmpty() && alarms.size() != 1) {
            problems.add("atteso 1 allarme, trovati " + alarms.size());
        }
        for (Collected.Alarm a : alarms) {
            if (!data.ip().equals(a.attackerIp())) {
                problems.add("allarme " + a.id() + " attribuito a " + a.attackerIp()
                        + " e non al runner " + data.ip());
            }
        }

        RunReport run = data.run();
        problems.addAll(identityProblems(data));
        return new Verdict(chain.scenarioId(),
                run == null ? null : run.runId(), data.ip(),
                run == null ? null : run.start(), run == null ? null : run.end(),
                problems.isEmpty() ? Verdict.PASSED : Verdict.FAILED, problems,
                List.copyOf(expected), List.copyOf(observed), List.copyOf(missing), List.copyOf(extra),
                run == null ? List.of() : run.steps(), data.eventsFromRunner(), alarms);
    }

    /**
     * User-Agent e banner SSH impostati dalla catena devono comparire negli eventi (RF16, RF21). Solo
     * negli eventi dall'indirizzo del runner: in un pivot il client è un programma dell'esca.
     */
    private static Set<String> identityProblems(Collected data) {
        Set<String> problems = new TreeSet<>();
        if (data.run() == null || data.run().client() == null) {
            return problems;
        }
        String agent = data.run().client().userAgent();
        String banner = data.run().client().sshBanner() == null ? null : "SSH-2.0-" + data.run().client().sshBanner();
        for (Collected.Alarm alarm : data.alarms()) {
            for (Collected.Event e : alarm.events()) {
                if (!data.ip().equals(e.sourceIp())) {
                    continue;
                }
                Collected.Fingerprint f = e.fingerprint();
                if (agent != null && "web".equals(e.trapType()) && (f == null || !agent.equals(f.userAgent()))) {
                    problems.add("User-Agent impostato «" + agent + "», rilevato «" + (f == null ? null : f.userAgent()) + "»");
                }
                if (banner != null && "ssh".equals(e.trapType()) && (f == null || !banner.equals(f.sshBanner()))) {
                    problems.add("banner SSH impostato «" + banner + "», rilevato «" + (f == null ? null : f.sshBanner()) + "»");
                }
            }
        }
        return problems;
    }

    /** Ciò che toglie valore alla prova prima ancora di guardare gli allarmi. */
    private static List<String> executionProblems(Chain chain, Collected data) {
        List<String> problems = new ArrayList<>();
        RunReport run = data.run();
        if (run == null) {
            problems.add("la catena non ha prodotto i dati dell'esecuzione");
        } else {
            if (!chain.scenarioId().equals(run.scenario())) {
                problems.add("i dati sono dello scenario " + run.scenario() + ", non di " + chain.scenarioId());
            }
            if (!RunReport.DONE.equals(run.result())) {
                problems.add("catena non completata: " + run.error());
            }
        }
        if (!data.complete()) {
            problems.add("gli eventi non sono stati esaminati tutti in tempo");
        }
        if (data.eventsFromRunner() == 0) {
            problems.add("nessun evento arrivato da " + data.ip() + ": la prova non vale");
        }
        return problems;
    }

    private static Set<ExpectedAlert> sorted(Collection<ExpectedAlert> pairs) {
        Set<ExpectedAlert> set = new TreeSet<>(ORDER);
        set.addAll(pairs);
        return set;
    }

    private static Set<ExpectedAlert> minus(Set<ExpectedAlert> a, Set<ExpectedAlert> b) {
        Set<ExpectedAlert> rest = sorted(a);
        rest.removeAll(b);
        return rest;
    }

    private static String text(Set<ExpectedAlert> pairs) {
        return pairs.stream().map(p -> p.technique() + "/" + p.trap()).collect(Collectors.joining(", "));
    }
}
