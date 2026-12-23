# schemas
event.schema.json (formato degli eventi): responsabile Libera.
chain.schema.json (formato delle catene d'attacco): responsabile Roberta.

## Schema evento, versione 1
- `trap_id` e `trap_type` li decide il collettore dal token con cui la sorgente si è autenticata
  (RS3), mai da un campo scritto nella riga di log: un attaccante che scrive testo nel pannello o
  nel database non può far risultare un evento come proveniente da un'altra esca.
- `trap_id` è quello della tabella `traps` (`web-01`, `ssh-01`, `db-01`, `git-01`): massimo 10
  caratteri, come la colonna.
- `chain_run_id`: l'esecuzione della catena di prova, quando nota; `null` per un attacco reale.
- `honeytoken.token_id` è uno del catalogo (`HT-01`...): l'uso di un honeytoken lo vede il
  database esca, dal ruolo con cui avviene il login (README principale, "Honeytoken nelle esche").
- `uuid`, `date-time` e `ipv4` vengono controllati davvero: nella bozza 2020-12 `format` è solo
  un'annotazione e il validatore va configurato per controllarlo (`common/EventSchema.java`).

Corrispondenza con il database eventi (`collector/db/01_schema.sql`): `timestamp` -> `timestamp_`,
`payload` -> `details`, `honeytoken.token_id` -> `honeytoken_id`; gli altri campi hanno lo stesso
nome. La stessa corrispondenza, in SQL, è in `tests/collector/inserisci-evento.sql`.

Prove: `./mvnw -pl common verify` e `bash tests/collector/db-schema.sh`.
