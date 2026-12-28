package it.poliba.decoy.orchestrator.compare;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import it.poliba.decoy.orchestrator.chain.Chain.ExpectedAlert;
import it.poliba.decoy.orchestrator.run.RunReport;
import java.util.List;

/**
 * Il report di una catena (RF14, RF18): chi ha attaccato e quando, com'è andato ogni step, cosa
 * doveva essere rilevato e cosa lo è stato. chains.sh lo salva in target/e2e/&lt;scenario&gt;.json.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Verdict(
        String scenario,
        @JsonProperty("run_id") String runId,
        String ip,
        @JsonProperty("inizio") String start,
        @JsonProperty("fine") String end,
        @JsonProperty("esito") String result,
        @JsonProperty("problemi") List<String> problems,
        @JsonProperty("atteso") List<ExpectedAlert> expected,
        @JsonProperty("osservato") List<ExpectedAlert> observed,
        @JsonProperty("mancanti") List<ExpectedAlert> missing,
        @JsonProperty("in_piu") List<ExpectedAlert> extra,
        @JsonProperty("step") List<RunReport.StepResult> steps,
        @JsonProperty("eventi_dal_runner") Integer eventsFromRunner,
        @JsonProperty("allarmi") List<Collected.Alarm> alarms) {

    public static final String PASSED = "superata";
    public static final String FAILED = "fallita";
}
