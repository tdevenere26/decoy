package it.poliba.decoy.collector;

import it.poliba.decoy.collector.adapter.BadLineException;
import it.poliba.decoy.collector.adapter.LogAdapter;
import it.poliba.decoy.common.EventSchema;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.node.ObjectNode;

/**
 * Da righe di log grezze di una sorgente autenticata a eventi salvati.
 *
 * <p>Per ogni riga: adattatore del tipo di esca, identità dell'evento, controllo sullo schema
 * comune, salvataggio. Una riga sbagliata viene contata e scartata senza fermare le altre: un
 * attaccante che riesce a scrivere una riga strana nel log non blocca la raccolta.
 */
@Service
public class IngestService {

    private static final Logger LOG = LoggerFactory.getLogger(IngestService.class);
    private static final int LOGGED_CHARS = 200;

    private final Map<String, LogAdapter> adapters = new HashMap<>();
    private final EventSchema schema;
    private final EventStore store;
    private final TechniqueMap techniques;
    private final HoneytokenReads reads;
    private final int maxLineChars;

    public IngestService(List<LogAdapter> adapters, EventSchema schema, EventStore store,
            CollectorProperties props, TechniqueMap techniques, HoneytokenReads reads) {
        for (LogAdapter a : adapters) {
            if (this.adapters.put(a.trapType(), a) != null) {
                throw new IllegalStateException("due adattatori per il tipo " + a.trapType());
            }
        }
        this.schema = schema;
        this.store = store;
        this.techniques = techniques;
        this.reads = reads;
        this.maxLineChars = props.maxLineChars();
    }

    public IngestResult ingest(Source source, List<String> lines) {
        int accepted = 0;
        int duplicates = 0;
        int ignored = 0;
        int rejected = 0;
        LogAdapter adapter = adapters.get(source.trapType());
        List<HoneytokenReads.Place> places = reads.placesOf(source.trapId());
        for (String line : lines) {
            Outcome o;
            try {
                o = translate(source, adapter, places, line);
            } catch (BadLineException ex) {
                o = Outcome.rejected(ex.getMessage());
            }
            if (o.rejectReason() != null) {
                rejected++;
                LOG.warn("riga di {} respinta: {} | {}", source.trapId(), o.rejectReason(), preview(line));
            } else if (o.event() == null) {
                ignored++;
            } else if (store.insert(o.event())) {
                accepted++;
            } else {
                duplicates++;
            }
        }
        if (accepted > 0) {
            store.touch(source.trapId());
        }
        return new IngestResult(accepted, duplicates, ignored, rejected);
    }

    /** Esito di una riga: evento da salvare, riga ignorata (entrambi null) o motivo del rifiuto. */
    private record Outcome(ObjectNode event, String rejectReason) {
        static final Outcome IGNORED = new Outcome(null, null);

        static Outcome rejected(String why) {
            return new Outcome(null, why);
        }
    }

    private Outcome translate(Source source, LogAdapter adapter, List<HoneytokenReads.Place> places,
            String line) {
        if (line == null) {
            return Outcome.rejected("riga mancante");
        }
        if (line.length() > maxLineChars) {
            return Outcome.rejected("riga più lunga di " + maxLineChars + " caratteri");
        }
        if (adapter == null) {
            return Outcome.rejected("nessun adattatore per il tipo " + source.trapType());
        }
        Optional<ObjectNode> ev = adapter.translate(line);
        if (ev.isEmpty()) {
            return Outcome.IGNORED;
        }
        ObjectNode e = ev.get();
        e.put("event_id", eventId(source, line).toString());
        e.put("trap_id", source.trapId());
        e.put("trap_type", source.trapType());
        if (!e.has("chain_run_id")) {
            e.putNull("chain_run_id");
        }
        HoneytokenReads.mark(e, source.trapType(), places); // prima: la sua tecnica vale più di quella del tipo
        techniques.apply(e);
        List<String> errors = schema.validate(e);
        if (!errors.isEmpty()) {
            return Outcome.rejected("non rispetta lo schema evento: " + errors);
        }
        return new Outcome(e, null);
    }

    /**
     * Identità dell'evento derivata dalla riga: la stessa riga inviata due volte (Fluent Bit
     * ripete un invio non confermato) dà lo stesso event_id, e il database la salva una volta.
     */
    static UUID eventId(Source source, String line) {
        return UUID.nameUUIDFromBytes((source.trapId() + "\n" + line).getBytes(StandardCharsets.UTF_8));
    }

    /** Inizio della riga per il log, con i caratteri di controllo resi visibili (niente righe finte). */
    static String preview(String line) {
        if (line == null) {
            return "";
        }
        String s = line.length() > LOGGED_CHARS ? line.substring(0, LOGGED_CHARS) + "…" : line;
        StringBuilder b = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            b.append(Character.isISOControl(c) ? String.format("\\u%04x", (int) c) : String.valueOf(c));
        }
        return b.toString();
    }
}
