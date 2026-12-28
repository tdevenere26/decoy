package it.poliba.decoy.orchestrator.run;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * Cosa è successo eseguendo una catena: i dati che servono al confronto atteso/rilevato (RF14).
 * Il comando {@code run} lo scrive su stdout come JSON. Nessun valore di variabile: i messaggi
 * d'errore riportano ${nome} (vedi {@link ChainRunner}).
 *
 * @param start orari in UTC, formato ISO-8601
 * @param error motivo del fallimento, null se la catena è riuscita
 * @param client User-Agent e banner SSH impostati (RF21), null se la catena non li sceglie
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RunReport(
        String scenario,
        @JsonProperty("run_id") String runId,
        @JsonProperty("inizio") String start,
        @JsonProperty("fine") String end,
        @JsonProperty("esito") String result,
        @JsonProperty("errore") String error,
        @JsonProperty("step") List<StepResult> steps,
        @JsonProperty("client") ClientIdentity client) {

    public RunReport(String scenario, String runId, String start, String end, String result, String error,
            List<StepResult> steps) {
        this(scenario, runId, start, end, result, error, steps, null);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ClientIdentity(
            @JsonProperty("user_agent") String userAgent,
            @JsonProperty("ssh_banner") String sshBanner) {}

    public static final String DONE = "riuscita";
    public static final String FAILED = "fallita";
    public static final String NOT_RUN = "non_eseguito";

    /** Uno step. Se la catena si è fermata prima, l'esito è {@link #NOT_RUN} e gli orari mancano. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record StepResult(
            String id,
            @JsonProperty("tipo") String type,
            @JsonProperty("bersaglio") String target,
            @JsonProperty("inizio") String start,
            @JsonProperty("fine") String end,
            @JsonProperty("esito") String result,
            @JsonProperty("errore") String error) {}
}
