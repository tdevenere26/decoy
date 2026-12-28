package it.poliba.decoy.orchestrator.chain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Varianti di una catena (RF29) e regole degli step scambiabili. */
class VariantTest {

    private static Step step(String id, String command, Map<String, String> extract) {
        return new Step.Ssh(id, "ssh", "h:22", "u", "p", command, 5, extract);
    }

    private static Chain chain(List<List<String>> groups, Step... steps) {
        return new Chain("prova", "prova", List.of("h:22"), Map.of(), null, groups, List.of(steps),
                new Chain.Expected(List.of(new Chain.ExpectedAlert("T1078", "ssh"))));
    }

    private static List<String> ids(Variant v) {
        return v.chain().steps().stream().map(Step::id).toList();
    }

    private final Chain base = chain(List.of(List.of("b", "c")),
            step("a", "x", Map.of("v", "(x)")), step("b", "x", Map.of()), step("c", "${v}", Map.of()), step("d", "x", Map.of()));

    @Test
    void cambiaSoloGliStepScambiabiliEConservaGliAllarmiAttesi() {
        Variant one = Variant.of(base, 1);
        assertEquals(List.of("a", "c", "b", "d"), ids(one));
        assertEquals(List.of("a", "b", "c", "d"), ids(Variant.of(base, 2)));
        assertEquals(base.expected(), one.chain().expected());
        assertEquals(base.allowedTargets(), one.chain().allowedTargets());
        assertEquals(List.of(), ChainRules.check(one.chain()));
    }

    @Test
    void stessoNumeroStessaVariante() {
        assertEquals(Variant.of(base, 3), Variant.of(base, 3));
        assertNotEquals(Variant.of(base, 1).pauses(), Variant.of(base, 2).pauses());
        assertNotEquals(Variant.of(base, 1).chain().client(), Variant.of(base, 2).chain().client());
    }

    @Test
    void pausaPrimaDiOgniStepTranneIlPrimo() {
        List<Duration> pauses = Variant.of(base, 1).pauses();
        assertEquals(4, pauses.size());
        assertEquals(Duration.ZERO, pauses.get(0));
        assertTrue(pauses.subList(1, 4).stream().allMatch(p -> p.toMillis() >= 300 && p.toMillis() <= 3000), pauses.toString());
        assertTrue(Variant.none(base).pauses().stream().allMatch(Duration::isZero));
    }

    @Test
    void gruppiSbagliatiRespinti() {
        assertTrue(ChainRules.check(chain(List.of(List.of("a", "c")), base.steps().toArray(Step[]::new))).get(0).contains("consecutivi"));
        assertTrue(ChainRules.check(chain(List.of(List.of("a", "z")), base.steps().toArray(Step[]::new))).get(0).contains("non esiste"));
        assertTrue(ChainRules.check(chain(List.of(List.of("a", "b", "c")), base.steps().toArray(Step[]::new))).get(0).contains("${v}"));
        assertTrue(ChainRules.check(chain(List.of(List.of("a", "b"), List.of("b", "c")), base.steps().toArray(Step[]::new)))
                .stream().anyMatch(e -> e.contains("due volte")));
    }
}
