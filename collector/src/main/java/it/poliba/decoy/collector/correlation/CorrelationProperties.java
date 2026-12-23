package it.poliba.decoy.collector.correlation;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Regole della correlazione (application.properties, prefisso decoy.correlation).
 *
 * @param enabled se false la correlazione non gira da sola (i test la chiamano a mano)
 * @param idle pausa oltre la quale lo stesso indirizzo apre un allarme nuovo (10 minuti)
 * @param burstCount tentativi falliti, o pagine inesistenti, che da soli aprono un allarme (5)
 * @param burstWindow finestra in cui contarli (2 minuti)
 * @param settle attesa prima di esaminare un evento: righe di esche diverse arrivano con
 *     qualche secondo di differenza, e vanno esaminate in ordine di tempo (10 secondi)
 */
@ConfigurationProperties("decoy.correlation")
public record CorrelationProperties(boolean enabled, Duration idle, int burstCount,
        Duration burstWindow, Duration settle) {
}
