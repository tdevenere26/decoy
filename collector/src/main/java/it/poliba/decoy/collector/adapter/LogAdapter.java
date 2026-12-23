package it.poliba.decoy.collector.adapter;

import java.util.Optional;
import tools.jackson.databind.node.ObjectNode;

/**
 * Traduce una riga di log di un tipo di esca nell'evento comune (schemas/event.schema.json).
 *
 * <p>Un adattatore per tipo di esca: per un'esca nuova basta un adattatore nuovo, il resto del
 * collettore non cambia (contratto dei plugin, RF2). L'adattatore compila timestamp,
 * event_type, source_ip e, quando li conosce, session_id, fingerprint, honeytoken e payload.
 * event_id, trap_id e trap_type li aggiunge il collettore.
 */
public interface LogAdapter {

    /** Tipo di esca servito ("web", "ssh", "db", "git"). */
    String trapType();

    /**
     * Evento della riga, oppure vuoto se la riga è vera ma non descrive un'azione
     * dell'attaccante (per esempio il traffico dell'esca stessa).
     *
     * @throws BadLineException se la riga non è nel formato di questa esca
     */
    Optional<ObjectNode> translate(String line);
}
