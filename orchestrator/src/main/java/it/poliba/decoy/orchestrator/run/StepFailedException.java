package it.poliba.decoy.orchestrator.run;

/** Uno step non è andato a buon fine. Il messaggio dice perché, in italiano, senza password. */
public final class StepFailedException extends Exception {

    public StepFailedException(String message) {
        super(message);
    }

    public StepFailedException(String message, Throwable cause) {
        super(message, cause);
    }
}
