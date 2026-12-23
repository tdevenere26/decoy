package it.poliba.decoy.collector;

/**
 * Esito di una richiesta /ingest, riga per riga.
 *
 * @param accepted eventi nuovi salvati
 * @param duplicates righe già ricevute (stesso event_id): Fluent Bit ripete un invio non confermato
 * @param ignored righe vere che non sono azioni dell'attaccante
 * @param rejected righe non valide (formato sbagliato, evento che non rispetta lo schema)
 */
public record IngestResult(int accepted, int duplicates, int ignored, int rejected) {
}
