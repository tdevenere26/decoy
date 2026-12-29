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
- 429 quando una sorgente supera 200 righe al secondo dopo una riserva di 2000 (RNF5): Fluent Bit
  tiene le righe e riprova, quindi non si perde nulla. Un blocco solo passa sempre intero;
- 413 oltre 16 MB o 50.000 righe per richiesta (ben sopra i blocchi di Fluent Bit, che con un 413
  scarterebbe le righe), 400 se il corpo non è un array JSON;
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
- `bash tests/collector/integrita.sh`: impronte, ancore e scoperta delle manomissioni (RS6).
- `bash tests/collector/carico.sh`: carico oltre la soglia, anche con Fluent Bit vero (RNF5).

## Correlazione in allarmi (RF11)
`correlation/CorrelationService` gira ogni 2 secondi sugli eventi non ancora esaminati, in ordine di
tempo, dopo 10 secondi di attesa (righe di esche diverse arrivano con qualche secondo di
differenza). Regole, in quest'ordine:
1. **uso di un honeytoken**: l'uso di HT-k entra nell'allarme di chi lo ha **letto** nei 10 minuti
   prima (stesso IP, altrimenti l'ultimo lettore). Se nessuna lettura è nota vale la sua sessione,
   o l'unico indirizzo passato dall'esca dove era nascosto; se gli indirizzi sono più d'uno l'uso
   non si attribuisce a nessuno di loro. Non dipende dall'IP: chi usa HT-03 DALL'esca SSH arriva al
   database con l'IP dell'esca, ma finisce nell'allarme di chi era nell'esca;
2. **stessa sessione** (SSH, database): l'evento entra nell'allarme della sua sessione;
3. **stessa origine senza pause**: stesso IP, meno di 10 minuti dall'ultimo evento dell'allarme;
4. **apertura**: solo SQL injection, path traversal, lettura o uso di un honeytoken, oppure 5 login falliti (o
   5 pagine inesistenti) dallo stesso IP in 2 minuti. L'allarme prende anche gli eventi dello stesso
   IP dei 10 minuti prima (la ricognizione).

Login riusciti e pagine viste da soli non aprono allarmi (RNF6). `chain_run_id` non è usato.
L'allarme contiene: IP d'origine, evento che l'ha aperto, percorso ordinato (`path_`), esche
toccate in ordine (`traps`), tecniche MITRE presenti negli eventi, primo e ultimo evento.
Soglie in `application.properties` (`decoy.correlation.*`).

**Limite dichiarato:** se dall'esca SSH l'attaccante passa a un'altra esca SENZA usare un
honeytoken, quell'evento ha l'IP dell'esca e finisce in un allarme separato: il collettore non sa
quali indirizzi appartengono alle esche.

Gli eventi arrivati in ritardo danno lo stesso risultato dell'ordine giusto: si riesaminano solo
gli allarmi coinvolti.

Prove: `CorrelationIntegrationTest` su PostgreSQL vero e `tests/e2e/correlazione.sh` (quattro
visitatori: attacco web, pivot SSH con HT-03, navigazione normale con un cognome come «D'Amico»,
uso di un token letto da un altro).

## Lettura di un honeytoken (T1552.001)
Un evento che legge il posto di un honeytoken (`honeytokens.placed_in`) porta
`payload.honeytoken_read = "HT-k"` e la tecnica T1552.001: download del documento dal pannello,
comando SSH o riga digitata nella shell con il percorso del file, pagina del repository su Gitea. Il
clone resta T1213.003. Per un token nuovo basta la riga nel catalogo.
**Limite:** si riconosce il percorso scritto per intero; `cd /opt/backup; cat backup.conf` no.

## Creare e revocare honeytoken (RF6, RS8)
Serve `COLLECTOR_ADMIN_TOKEN` (almeno 32 caratteri) nel `.env`; vuoto = API chiusa.
- `POST /tokens` con `{"type":"credenziale|link|segreto","placed_in":"web-01:/documenti/nota.txt"}`:
  il valore si vede solo in questa risposta, nel catalogo resta l'impronta;
- `GET /tokens`: elenco senza valori; `POST /tokens/HT-05/revoca`: revoca.

Creare un token non lo scrive nell'esca. Un `link` aperto su web o git è riconosciuto da solo; una
`credenziale` nuova si riconosce quando viene letta, e quando viene usata solo se un'esca la accetta.

## Integrità e conservazione (RS6, RS15)
Ogni evento salvato ha `hash = SHA-256(hash precedente + evento)`. Ogni 30 secondi l'ultima impronta
va nel volume `anchors`, che monta solo il collettore. Verifica:
```
docker compose run --rm -T collector verifica
```
Esce con 0 se la catena è integra, 1 se è stata manomessa, 2 se non si può verificare. Restano
scoperti solo i tagli degli eventi arrivati dopo l'ultima ancora.

`EVENTS_RETENTION` nel `.env` (es. `P90D`) cancella gli eventi più vecchi, solo per segmenti già
ancorati, e il resto si verifica ancora. `PT0S`, il valore di base, non cancella nulla.

## Aggiungere un tipo di trappola (RF2)
Una classe che implementa `LogAdapter` e una cartella in `traps/`, senza modificare file esistenti: vedi
[traps/README.md](../traps/README.md). Schema SQL e schema evento non cambiano (`NewTrapTypeIntegrationTest`).
