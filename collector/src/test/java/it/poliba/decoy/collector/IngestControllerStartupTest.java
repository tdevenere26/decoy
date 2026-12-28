package it.poliba.decoy.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Prima che l'avvio sia completo i token non sono ancora nel database: il collettore deve
 * rispondere 503 (Fluent Bit rimanda le righe) e non 401 (le scarterebbe).
 */
class IngestControllerStartupTest {

    @Test
    void finoAllaFineDellAvvioRisponde503() throws Exception {
        CollectorProperties props = new CollectorProperties(null, null, null, 1024, 10, 100);
        // nessun registro dei token né richiesta: prima dell'avvio non devono essere usati
        IngestController c = new IngestController(null, null, props, null);

        assertEquals(503, c.ingest("Bearer un-token-qualsiasi", null).getStatusCode().value());
        assertEquals(503, c.health().getStatusCode().value());

        c.started();

        assertEquals(200, c.health().getStatusCode().value());
        assertEquals(401, c.ingest(null, null).getStatusCode().value());
    }
}
