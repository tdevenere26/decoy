## Correlazione degli eventi in allarmi (RF11)

Gli eventi dello stesso percorso, anche su esche diverse, finiscono in un unico allarme con la
sequenza ordinata; catene diverse non si mescolano; la navigazione normale non genera allarmi.

### Regole (in `collector/README.md`)
Stessa sessione; ponte dell'honeytoken (l'uso di HT-k si lega a chi è passato dall'esca dove era
nascosto, anche se arriva da un altro IP); stesso IP senza pause oltre 10 minuti; apertura solo
con SQL injection, path traversal, uso di honeytoken o raffiche (5 login falliti o 5 pagine
inesistenti in 2 minuti). `chain_run_id` non è usato: è un identificativo dell'orchestratore.

### Cosa cambia
- `collector/correlation/`: `CorrelationService` (ogni 2 s, dopo 10 s di attesa) e le soglie in
  `application.properties`.
- `collector/db/01_schema.sql`: in `alarms` le colonne `opened_by`, `first_event_at`,
  `last_event_at`, `traps`; in `events` la colonna `correlated` e gli indici.
- Nuova prova `tests/e2e/correlazione.sh` (sottorete `.10`) nel job e2e di isolation.

### Prove
- `CorrelationIntegrationTest`, 9 casi: catena web -> HT-01 (un allarme, percorso nell'ordine
  giusto), pivot SSH -> HT-03 dall'esca (un allarme con l'IP dell'attaccante), due catene dallo
  stesso IP a 15 minuti (due allarmi), due attaccanti contemporanei, navigazione normale (nessun
  allarme), 4 login falliti no / 5 sì, 5 troppo distanziati no, attesa di 10 s, ripetizione
  senza cambiamenti. Controprove: togliendo il ponte dell'honeytoken, la pausa o la soglia, i
  test corrispondenti falliscono.
- `tests/e2e/correlazione.sh`: tre visitatori contemporanei, ciascuno con il suo IP: A (attacco
  web) e B (pivot SSH con HT-03) un allarme ciascuno con il percorso giusto, C (navigazione
  normale) nessuno; in tutto 2 allarmi.

### Per chi ha già il laboratorio
Lo schema del database eventi è cambiato e si crea solo su un volume vuoto:
`docker compose rm -sf events-db collector && docker volume rm decoy_events-data`, poi
`docker compose up -d`. Si perdono solo gli eventi di prova già raccolti (Fluent Bit rilegge i
log dall'inizio solo se si cancella anche `decoy_shipper-state`).
