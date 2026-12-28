package it.poliba.decoy.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class SourceThrottleTest {

    private final AtomicLong nanos = new AtomicLong();
    private final SourceThrottle throttle = new SourceThrottle(100, 500, nanos::get); // 100/s, raffica 500

    private void passano(double secondi) {
        nanos.addAndGet((long) (secondi * 1e9));
    }

    @Test
    void sottoLaSogliaNonAspettaMai() {
        for (int i = 0; i < 100; i++) {
            assertEquals(0, throttle.waitSeconds("web-01"));
            throttle.charge("web-01", 90);
            passano(1);
        }
    }

    @Test
    void oltreLaRafficaAspettaQuantoBasta() {
        throttle.charge("web-01", 800);                          // 300 oltre la raffica
        assertEquals(4, throttle.waitSeconds("web-01"));         // 3 s per rientrare, poi si riparte
        assertEquals(0, throttle.waitSeconds("ssh-01"));         // le altre sorgenti non ne risentono
        passano(4);
        assertEquals(0, throttle.waitSeconds("web-01"));
    }

    @Test
    void unInvioPiuGrandeDellaRafficaPassaComunque() {
        // Fluent Bit ripete lo stesso blocco: se fosse troppo grande per la soglia non passerebbe mai
        assertEquals(0, throttle.waitSeconds("web-01"));
        throttle.charge("web-01", 10_000);
        passano(96);
        assertEquals(0, throttle.waitSeconds("web-01"));
    }

    @Test
    void ilCreditoNonSuperaLaRaffica() {
        passano(10_000);
        throttle.charge("web-01", 501);
        assertEquals(1, throttle.waitSeconds("web-01"));
    }
}
