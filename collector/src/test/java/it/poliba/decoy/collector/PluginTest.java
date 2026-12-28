package it.poliba.decoy.collector;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import it.poliba.decoy.collector.adapter.LogAdapter;
import it.poliba.decoy.common.EventSchema;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class PluginTest {

    /** Trappola di prova: esiste solo in questo test. */
    static class FtpAdapter implements LogAdapter {
        @Override
        public String trapType() {
            return "ftp";
        }

        @Override
        public Optional<ObjectNode> translate(String line) {
            ObjectNode e = JsonMapper.builder().build().createObjectNode();
            e.put("event_type", "login_attempt");
            return Optional.of(e);
        }
    }

    @Test
    void unAdattatoreNuovoVieneUsatoSenzaModificareIlServizio() {
        EventStore store = mock(EventStore.class);
        IngestService service = new IngestService(List.of(new FtpAdapter()), mock(EventSchema.class),
                store, new CollectorProperties(null, null, null, 1024, 10, 100), new TechniqueMap(),
                mock(HoneytokenReads.class), mock(HoneytokenLinks.class), new CredentialMask(null));

        service.ingest(new Source("ftp-01", "ftp"), List.of("riga di prova"));

        verify(store).insert(any());
    }
}
