package it.poliba.decoy.orchestrator.compare;

import com.fasterxml.jackson.annotation.JsonProperty;
import it.poliba.decoy.orchestrator.run.RunReport;
import java.util.List;

/**
 * I dati di un'esecuzione, raccolti da tests/e2e/chains.sh e passati a {@code compare} su stdin.
 *
 * @param run ciò che ha scritto il comando {@code run}; null se non ha scritto nulla
 * @param ip indirizzo del runner in questa esecuzione
 * @param complete false se entro il tempo massimo restavano eventi non ancora esaminati
 * @param eventsFromRunner eventi arrivati al collettore dall'indirizzo del runner
 * @param alarms allarmi con almeno un evento di questa esecuzione, di chiunque siano
 */
public record Collected(
        RunReport run,
        String ip,
        @JsonProperty("raccolta_completa") Boolean complete,
        @JsonProperty("eventi_dal_runner") Integer eventsFromRunner,
        @JsonProperty("allarmi") List<Alarm> alarms) {

    /** I nomi sono quelli delle colonne del database eventi. */
    public record Alarm(
            @JsonProperty("alarm_id") String id,
            @JsonProperty("attacker_ip") String attackerIp,
            @JsonProperty("opened_by") String openedBy,
            @JsonProperty("first_event_at") String firstEventAt,
            @JsonProperty("last_event_at") String lastEventAt,
            @JsonProperty("eventi") List<Event> events) {}

    public record Event(
            @JsonProperty("event_id") String id,
            String timestamp,
            @JsonProperty("trap_type") String trapType,
            @JsonProperty("event_type") String eventType,
            @JsonProperty("source_ip") String sourceIp,
            @JsonProperty("mitre_technique") String technique,
            Fingerprint fingerprint) {

        public Event(String id, String timestamp, String trapType, String eventType, String sourceIp,
                String technique) {
            this(id, timestamp, trapType, eventType, sourceIp, technique, null);
        }
    }

    /** L'impronta del client rilevata dalle esche (RF16). */
    public record Fingerprint(
            @JsonProperty("user_agent") String userAgent,
            @JsonProperty("ssh_banner") String sshBanner) {}
}
