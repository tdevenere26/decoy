package it.poliba.decoy.collector;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Soglia di righe al secondo per ogni sorgente (RNF5): un'esca sotto un attacco rumoroso non deve
 * togliere il collettore alle altre.
 *
 * <p>Ogni sorgente ha un credito che si ricarica fino a {@code burst}. Un invio passa se il credito
 * non è esaurito, e può portarlo sotto zero: Fluent Bit ripete sempre lo stesso blocco, quindi un
 * blocco più grande della soglia deve poter passare, altrimenti non arriverebbe mai. Chi è sotto
 * zero riceve 429: Fluent Bit 5.2.2 tiene le righe e ritenta (con gli altri 4xx le scarterebbe).
 */
@Component
class SourceThrottle {

    private final double perSecond;
    private final double burst;
    private final LongSupplier nanos;
    private final Map<String, Credit> credits = new ConcurrentHashMap<>();

    private record Credit(double value, long at) {
    }

    @Autowired
    SourceThrottle(@Value("${decoy.collector.max-events-per-second:200}") int perSecond,
            @Value("${decoy.collector.max-burst:2000}") int burst) {
        this(perSecond, burst, System::nanoTime);
    }

    SourceThrottle(int perSecond, int burst, LongSupplier nanos) {
        if (perSecond < 1 || burst < 1) {
            throw new IllegalArgumentException("la soglia per sorgente deve essere almeno 1");
        }
        this.perSecond = perSecond;
        this.burst = burst;
        this.nanos = nanos;
    }

    /** 0 se la sorgente può inviare adesso, altrimenti tra quanti secondi riprovare. */
    int waitSeconds(String trapId) {
        double credit = now(credits.get(trapId)).value();
        return credit > 0 ? 0 : (int) Math.floor(-credit / perSecond) + 1;
    }

    /** Conta le righe di un invio accettato. */
    void charge(String trapId, int lines) {
        credits.compute(trapId, (k, c) -> {
            Credit n = now(c);
            return new Credit(n.value() - lines, n.at());
        });
    }

    private Credit now(Credit c) {
        long t = nanos.getAsLong();
        return c == null ? new Credit(burst, t)
                : new Credit(Math.min(burst, c.value() + (t - c.at()) / 1e9 * perSecond), t);
    }
}
