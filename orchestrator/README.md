# Orchestratore delle catene

Esegue le catene di attacco descritte in [`scenarios/`](../scenarios/README.md), senza intervento
manuale, e confronta gli allarmi attesi con quelli rilevati da Decoy. Responsabile: Roberta.

È l'attaccante automatico del laboratorio: gira in un container che sta solo su `decoy-net`, senza
cartelle montate e senza uscita verso Internet, e contatta solo i bersagli elencati in
`allowed_targets` della catena.

## Comandi

```bash
docker compose --profile tools run --rm orchestrator validate /scenarios/A-web.yaml   # controlla, non contatta nessuno
docker compose --profile tools run --rm -T orchestrator run /scenarios/A-web.yaml     # esegue
docker compose --profile tools run --rm -T orchestrator run /scenarios/A-web.yaml --variant 1   # variante 1 (RF29)
docker run --rm -i --network none decoy/orchestrator compare /scenarios/A-web.yaml < dati.json
```

Le catene sono dentro l'immagine: dopo averne cambiata una, `docker compose build orchestrator`.

Su stdout va solo il risultato, JSON su una riga; i log vanno su stderr.

| Codice d'uscita | Significato |
|---|---|
| 0 | tutto bene |
| 1 | uno step della catena è fallito |
| 2 | catena o dati non validi, oppure comando scritto male |
| 3 | `compare`: atteso e rilevato non coincidono |

## Cosa fa `run`

Esegue gli step in ordine. Ogni step può estrarre valori dal proprio output (`extract`) e passarli
ai successivi come `${nome}`. Al primo che fallisce la catena si ferma; il risultato elenca comunque
tutti gli step (`riuscita`, `fallita`, `non_eseguito`), con orari e `run_id`.

- **Segreti.** Nei log e nel risultato compaiono i nomi delle variabili, mai i valori: comandi,
  URL e query sono quelli scritti nella catena, di un valore estratto si scrive solo la lunghezza, e
  nei messaggi d'errore ogni valore di almeno tre caratteri torna a essere `${nome}`. Restano
  visibili i valori scritti nello YAML direttamente dentro uno step, che sono già nel repository.
- **`run_id`**: 20 cifre esadecimali casuali, quante ne accetta `chain_run_id` nel database eventi.
- **HTTP**: `timeout_seconds` vale per tutta la richiesta, corpo compreso; il corpo può essere al
  massimo 1 MiB; i redirect non si seguono. Nel percorso i valori delle variabili sono codificati
  (`/` diventa `%2F`): una variabile è un pezzo del percorso, non un percorso.
- **SSH**: solo la password scritta nella catena. Chiavi e `~/.ssh/config` di chi lancia non contano.
- **Database**: per il driver il tempo massimo vale separatamente per connessione e query.

## Cosa fa `compare`

Legge da stdin i dati raccolti da `tests/e2e/chains.sh`:

```json
{"run": {"...": "il risultato di run, oppure null"},
 "ip": "10.89.32.11", "raccolta_completa": true, "eventi_dal_runner": 5,
 "allarmi": [{"alarm_id": "...", "attacker_ip": "...", "opened_by": "...",
              "eventi": [{"trap_type": "web", "mitre_technique": "T1190", "...": "..."}]}]}
```

Confronta le coppie (tecnica, tipo di esca) degli eventi negli allarmi con `expected.alerts`.
È rosso se:

- manca una coppia attesa, o ce n'è una in più;
- un attacco non apre esattamente un allarme, o l'allarme non è attribuito all'indirizzo del runner;
- la catena benigna apre un allarme;
- la catena non è arrivata in fondo;
- non è arrivato nessun evento dal runner, o alcuni non sono stati esaminati in tempo: zero allarmi
  senza eventi non dimostrano nulla.

Il report contiene `scenario`, `run_id`, `ip`, `inizio`, `fine`, `step`, `atteso`, `osservato`,
`mancanti`, `in_piu`, `problemi`, `allarmi` ed `esito` (`superata` o `fallita`).

## Prove

```bash
./mvnw -B -pl orchestrator -am verify     # test Java (serve Docker: PostgreSQL vero)
bash tests/e2e/runner-confinato.sh        # il runner è chiuso su decoy-net (RS9-RS11)
bash tests/e2e/chains.sh                  # tutte le catene e il confronto degli allarmi
bash tests/e2e/chains.sh A-web benigna    # solo alcune
```

`chains.sh` dà a ogni catena un indirizzo diverso (`tests/e2e/compose.chains.yaml`), ripristina le
esche dopo ognuna con `scripts/reset-esche.sh` e scrive in `target/e2e/` un report JSON per catena e
`summary.md`.
