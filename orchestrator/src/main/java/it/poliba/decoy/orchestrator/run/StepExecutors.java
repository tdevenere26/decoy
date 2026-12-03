package it.poliba.decoy.orchestrator.run;

import it.poliba.decoy.orchestrator.chain.Step;
import java.util.Map;

/**
 * Smista ogni step al suo executor, in base al tipo. Lo switch è esaustivo sui tre tipi di
 * {@link Step}: se un giorno se ne aggiungesse un quarto, il compilatore segnalerebbe qui che
 * manca un caso. Nessun cast: ogni ramo riceve già il tipo giusto.
 *
 * <p>Tiene un solo {@link HttpStepExecutor} per tutta la catena, così la sessione web (il cookie)
 * sopravvive da uno step all'altro: l'attaccante entra una volta e resta dentro.
 */
public final class StepExecutors implements StepExecutor, AutoCloseable {

    private final SshStepExecutor ssh = new SshStepExecutor();
    private final HttpStepExecutor http = new HttpStepExecutor();
    private final DbStepExecutor db = new DbStepExecutor();

    @Override
    public String execute(Step step, Map<String, String> values) throws StepFailedException {
        return switch (step) {
            case Step.Ssh s -> ssh.execute(s, values);
            case Step.Http h -> http.execute(h, values);
            case Step.Db d -> db.execute(d, values);
        };
    }

    @Override
    public void close() {
        ssh.close();
        http.close();
    }
}
