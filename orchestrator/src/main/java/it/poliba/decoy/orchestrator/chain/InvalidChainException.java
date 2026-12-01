package it.poliba.decoy.orchestrator.chain;

import java.util.List;

/** La catena non rispetta lo schema o le regole: contiene TUTTI gli errori trovati, non solo il primo. */
public final class InvalidChainException extends Exception {

    private final List<String> errors;

    public InvalidChainException(String file, List<String> errors) {
        super("catena non valida (" + file + "):\n  - " + String.join("\n  - ", errors));
        this.errors = List.copyOf(errors);
    }

    public List<String> errors() {
        return errors;
    }
}
