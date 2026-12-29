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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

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
    private static final char REPLACEMENT = '\uFFFD';
    /** Motivi in cui la parte dopo ": " è scritta dal collettore; negli altri può venire dalla riga. */
    private static final List<String> SAFE_REASONS = List.of("campo mancante: ",
            "non rispetta lo schema evento: ", "nessun adattatore per il tipo ");

    private final Map<String, LogAdapter> adapters = new HashMap<>();
    private final EventSchema schema;
    private final EventStore store;
    private final TechniqueMap techniques;
    private final HoneytokenReads reads;
    private final HoneytokenLinks links;
    private final CredentialMask mask;
    private final int maxLineChars;

    public IngestService(List<LogAdapter> adapters, EventSchema schema, EventStore store,
            CollectorProperties props, TechniqueMap techniques, HoneytokenReads reads, HoneytokenLinks links,
            CredentialMask mask) {
        for (LogAdapter a : adapters) {
            if (this.adapters.put(a.trapType(), a) != null) {
                throw new IllegalStateException("due adattatori per il tipo " + a.trapType());
            }
        }
        this.schema = schema;
        this.store = store;
        this.techniques = techniques;
        this.reads = reads;
        this.links = links;
        this.mask = mask;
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
                if (o.event() != null) {
                    if (store.insert(o.event())) {
                        accepted++;
                    } else {
                        duplicates++;
                    }
                    continue;
                }
            } catch (BadLineException ex) {
                o = Outcome.rejected(safeReason(ex.getMessage()));
            } catch (DataIntegrityViolationException ex) {
                // ritentare non servirebbe: con un errore 500 Fluent Bit ripeterebbe l'invio
                // all'infinito, e una riga sola fermerebbe la sorgente
                o = Outcome.rejected("il database non accetta l'evento");
            }
            if (o.rejectReason() != null) {
                rejected++;
                LOG.warn("riga di {} respinta: {} | {}", source.trapId(), o.rejectReason(), describe(source, line));
            } else {
                ignored++;
            }
        }
        if (accepted + duplicates + ignored > 0) {
            store.signal(source.trapId());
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
        neutralize(e);
        e.put("event_id", eventId(source, line).toString());
        e.put("trap_id", source.trapId());
        e.put("trap_type", source.trapType());
        if (!e.has("chain_run_id")) {
            e.putNull("chain_run_id");
        }
        HoneytokenReads.mark(e, source.trapType(), places); // prima: la sua tecnica vale più di quella del tipo
        techniques.apply(e);
        links.mark(e); // dopo: aprire un link non è T1078, la tecnica degli altri usi di honeytoken
        mask.apply(e); // per ultima: chi riconosce le letture deve vedere il comando intero
        List<String> errors = schema.validate(e);
        if (!errors.isEmpty()) {
            // solo i campi sbagliati: il messaggio della libreria può ripetere il valore
            return Outcome.rejected("non rispetta lo schema evento: "
                    + errors.stream().map(x -> x.contains(": ") ? x.substring(0, x.indexOf(": ")) : x).distinct().toList());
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

    /**
     * La riga respinta, per il log: MAI il contenuto. Può esserci una password (digitata nel campo
     * sbagliato, o dentro un comando) o testo scelto dall'attaccante per confondere chi legge.
     * Lunghezza e impronta bastano a ritrovarla nel log dell'esca, che resta l'originale.
     */
    private static String describe(Source source, String line) {
        return line == null ? "vuota" : line.length() + " caratteri, impronta " + eventId(source, line);
    }

    private static String safeReason(String reason) {
        int value = reason.indexOf(": ");
        return value < 0 || SAFE_REASONS.stream().anyMatch(reason::startsWith) ? reason
                : reason.substring(0, value) + " (valore omesso)";
    }

    /**
     * Sostituisce i caratteri che PostgreSQL non può salvare in un jsonb (NUL e surrogati spaiati).
     * Gli altri caratteri di controllo restano: sono la prova di quello che è stato inviato.
     */
    private static void neutralize(ObjectNode o) {
        for (String name : List.copyOf(o.propertyNames())) {
            JsonNode v = clean(o.get(name));
            String safe = clean(name);
            if (!safe.equals(name)) {
                o.remove(name);
            }
            o.set(safe, v);
        }
    }

    private static JsonNode clean(JsonNode v) {
        if (v instanceof ObjectNode child) {
            neutralize(child);
        } else if (v instanceof ArrayNode a) {
            for (int i = 0; i < a.size(); i++) {
                a.set(i, clean(a.get(i)));
            }
        } else if (v.isString()) {
            return StringNode.valueOf(clean(v.asString()));
        }
        return v;
    }

    private static String clean(String s) {
        StringBuilder b = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                i++;
            } else if (c == 0 || Character.isSurrogate(c)) {
                b = b == null ? new StringBuilder(s) : b;
                b.setCharAt(i, REPLACEMENT);
            }
        }
        return b == null ? s : b.toString();
    }
}
