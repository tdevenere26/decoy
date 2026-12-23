package it.poliba.decoy.collector.adapter;

/** La riga non è nel formato atteso per la sua esca: viene respinta e contata. */
public class BadLineException extends RuntimeException {

    public BadLineException(String reason) {
        super(reason);
    }
}
