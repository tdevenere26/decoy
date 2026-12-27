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
  Limite: due righe **identiche** della stessa esca diventano un evento solo. Succede solo se la
  riga non ha un orario abbastanza preciso: `access.log` di Gitea ha i secondi, quindi due
  richieste identiche (stesso IP, utente, percorso, stato, byte e user-agent) nello stesso
  secondo contano una volta. Pannello web, proxy SSH e PostgreSQL scrivono l'orario con i
  millisecondi o più, e nelle loro righe ci sono anche identificativi di sessione o processo.

| Esca | Righe lette | Eventi |
|---|---|---|
| web-01 | `events.jsonl` del pannello | login, SQL injection, path traversal, pagine, 404, accesso negato |
| db-01 | log `jsonlog` di PostgreSQL | uso di HT-01/02/03 (login con il ruolo del token), login falliti |
| git-01 | `access.log` di Gitea | clone/push, login, accessi negati, 404 |
| ssh-01 | `events.jsonl` del proxy SSH (fuori dall'esca) | login riusciti e falliti, apertura e chiusura di shell e comandi con la registrazione .cast |

Righe ignorate (non sono azioni dell'attaccante): connessioni locali del database, quelle del
pannello web (ruolo `panel_app`), comandi SQL e disconnessioni, il seguito di un clone.

## Risposte
- 503 finché l'avvio non è completo (i token non sono ancora nel database): Fluent Bit rimanda le
  righe, mentre con un 401 le scarterebbe;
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

## Correlazione in allarmi (RF11)
`correlation/CorrelationService` gira ogni 2 secondi sugli eventi non ancora esaminati, in ordine di
tempo, dopo 10 secondi di attesa (righe di esche diverse arrivano con qualche secondo di
differenza). Regole, in quest'ordine:
1. **stessa sessione** (SSH, database): l'evento entra nell'allarme della sua sessione;
2. **ponte dell'honeytoken**: l'uso di HT-k entra nell'allarme di chi è passato, nei 10 minuti
   prima, dall'esca dove HT-k era nascosto (preferendo lo stesso IP). Non dipende dall'IP: chi usa
   HT-03 DALL'esca SSH arriva al database con l'IP dell'esca, ma finisce nell'allarme di chi era
   nell'esca;
3. **stessa origine senza pause**: stesso IP, meno di 10 minuti dall'ultimo evento dell'allarme;
4. **apertura**: solo SQL injection, path traversal, uso di honeytoken, oppure 5 login falliti (o
   5 pagine inesistenti) dallo stesso IP in 2 minuti. L'allarme prende anche gli eventi dello stesso
   IP dei 10 minuti prima (la ricognizione).

Login riusciti e pagine viste da soli non aprono allarmi (RNF6). `chain_run_id` non è usato.
L'allarme contiene: IP d'origine, evento che l'ha aperto, percorso ordinato (`path_`), esche
toccate in ordine (`traps`), tecniche MITRE presenti negli eventi, primo e ultimo evento.
Soglie in `application.properties` (`decoy.correlation.*`).

**Limite dichiarato:** se dall'esca SSH l'attaccante passa a un'altra esca SENZA usare un
honeytoken, quell'evento ha l'IP dell'esca e finisce in un allarme separato: il collettore non sa
quali indirizzi appartengono alle esche.

Prove: `CorrelationIntegrationTest` (9 casi su PostgreSQL vero) e `tests/e2e/correlazione.sh`
(tre visitatori contemporanei: attacco web, pivot SSH con HT-03, navigazione normale).
