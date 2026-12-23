## Schema evento e database eventi: correzioni per il collettore (passo 8)

Unisce il ramo `libera/database` (schema evento, esempi, schema SQL: i commit restano di Libera)
e lo corregge, perché il collettore possa salvare davvero gli eventi delle quattro esche.

### Problemi trovati nel ramo di Libera
- Gli esempi non entravano nel database: `trap_id` come `web-panel-01` (12 caratteri) contro la
  colonna `varchar(10)` e le trappole iniziali `web-01`... (`value too long for type character
  varying(10)`, riprodotto da `tests/collector/db-schema.sh` sui file originali).
- Gli honeytoken degli esempi non corrispondevano alle esche: HT-02 è in Gitea, HT-03 nell'esca SSH.
- `chain_run_id` c'era nella tabella ma non nello schema JSON (con `additionalProperties: false`
  un evento che lo portava veniva respinto).
- `format` (uuid, date-time, ipv4) non veniva controllato: nella bozza 2020-12 è solo
  un'annotazione. `999.1.1.1` passava come indirizzo valido.
- `ssh_banner varchar(30)` troppo corto per un banner reale (fino a 255 caratteri, RFC 4253).

### Cosa cambia
- `schemas/event.schema.json`: `trap_id` con lo stesso formato e la stessa lunghezza della tabella,
  `chain_run_id`, honeytoken solo del catalogo (`HT-nn`), limiti di lunghezza uguali alle colonne.
- `schemas/examples/`: un esempio per esca con `trap_id`, honeytoken e posizioni veri.
- `collector/db/01_schema.sql`: colonne `mitre_technique` e `fingerprint` in `events`, controlli
  su `trap_type` e `status`, catalogo HT-01/02/03 con le posizioni vere e **nessun valore
  segreto** (come conservarlo lo decide il passo 5).
- Nuovo modulo `common`: `EventSchema` valida un evento contro lo schema, con i formati attivi.
- Nuovo workflow `eventi.yml`.
- I file JSON di Libera passano da fine riga Windows (CRLF) a Unix (LF), come il resto del repository.

### Prove
- `./mvnw -pl common verify`: 18 test, i 4 esempi validi e 14 casi sbagliati respinti.
- `bash tests/collector/db-schema.sh`: schema creato da zero, 4 esempi salvati, trappole,
  honeytoken e trap_id troppo lunghi respinti. Sui file originali del ramo dà 8 FAIL.

### Non in questa PR
Il servizio del collettore, l'autenticazione delle sorgenti, Fluent Bit e gli eventi del proxy SSH:
arrivano nelle PR successive del passo 8.
