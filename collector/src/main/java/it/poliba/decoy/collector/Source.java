package it.poliba.decoy.collector;

/**
 * Sorgente autenticata: la trappola a cui appartiene il token presentato.
 *
 * <p>trap_id e trap_type di ogni evento vengono da qui, mai dal contenuto della riga di log
 * (RS3): un attaccante che scrive testo nel pannello o nel database non può far risultare un
 * evento come proveniente da un'altra esca.
 */
public record Source(String trapId, String trapType) {
}
