package it.poliba.decoy.orchestrator.run;

/**
 * Esegue uno step sul bersaglio. Implementazioni: {@link SshStepExecutor} (vera) e una finta nei
 * test di {@link ChainRunner}, che così si provano senza rete.
 */
public interface StepExecutor {

    /**
     * @return l'output standard del comando, se è terminato con codice 0
     * @throws StepFailedException connessione o login falliti, tempo scaduto, codice d'uscita diverso da 0
     */
    String execute(SshCommand command) throws StepFailedException;
}
