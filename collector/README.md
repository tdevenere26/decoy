# collector
Collettore Spring Boot degli eventi (passo 3 di Libera, RF9 RS3). Responsabile: Libera.

## Come funziona
- `POST /ingest` con `Authorization: Bearer <token>` e, nel corpo, l'array che invia Fluent Bit:
  `[{"log": "riga di log grezza"}, ...]`.
- Il token dice da quale trappola arriva la richiesta: **trap_id e trap_type vengono dal token,
  mai dalla riga** (RS3). Un token per sorgente (`COLLECTOR_TOKEN_WEB`, `_SSH`, `_DB`, `_GIT` nel
  `.env`), che ricevono solo il collettore e Fluent Bit. Nel database c'è solo l'impronta
  SHA-256; all'avvio i token del `.env` sostituiscono quelli salvati.
- Ogni riga passa dall'adattatore del suo tipo di esca (`adapter/`: uno per tipo, RF2), poi
  dal controllo sullo schema evento comune (modulo `common`), poi va nel database eventi.
- `event_id` deriva dalla riga: se Fluent Bit ripete un invio, l'evento non si duplica.

| Esca | Righe lette | Eventi |
|---|---|---|
| web-01 | `events.jsonl` del pannello | login, SQL injection, path traversal, pagine, 404, accesso negato |
| db-01 | log `jsonlog` di PostgreSQL | uso di HT-01/02/03 (login con il ruolo del token), login falliti |
| git-01 | `access.log` di Gitea | clone/push, login, accessi negati, 404 |
| ssh-01 | `events.jsonl` del proxy SSH (fuori dall'esca) | login riusciti e falliti, apertura e chiusura di shell e comandi con la registrazione .cast |

Righe ignorate (non sono azioni dell'attaccante): connessioni locali del database, quelle del
pannello web (ruolo `panel_app`), comandi SQL e disconnessioni, il seguito di un clone.

## Risposte
- 401 senza token o con un token sconosciuto (il corpo non viene letto);
- 413 oltre 1 MB o 1000 righe per richiesta, 400 se il corpo non è un array JSON;
- 200 con il conteggio: `{"accepted","duplicates","ignored","rejected"}`. Le righe sbagliate
  sono contate e scritte nel log del collettore, ma non fanno fallire la richiesta (Fluent Bit
  ripeterebbe all'infinito un invio che non può riuscire).

## Reti
`collector` sta su `mgmt-net` (dove arriverà Fluent Bit) e su `events-net`; `events-db` solo su
`events-net`. Nessuna esca è su queste reti.

## Prove
- `./mvnw -pl common,collector -am verify`: adattatori con righe di log VERE delle esche
  (`src/test/resources/log-reali`), collettore contro PostgreSQL vero (serve Docker).
- `bash tests/collector/db-schema.sh`: database eventi da zero con gli esempi dello schema.
- `bash tests/collector/compose.sh`: collettore nel docker-compose (token, reti, cambio token).
