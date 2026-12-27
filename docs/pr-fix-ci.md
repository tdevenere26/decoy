## Fix: CI rossa su main, password nel log del database esca, eventi persi all'avvio

Su `main` (`a18e6cc`) erano rossi `isolation`, nel passo della raccolta eventi, e il job `build-e-coverage` di `ci`, nel test del pannello.

### 1. Test del pannello
`02-ruoli.sh` richiede anche `HT03_SSH_DB_PASSWORD` da quando c'è l'honeytoken HT-03, ma `WebPanelIntegrationTest` non la passava: il PostgreSQL di prova si fermava all'avvio. Ora la riceve.

### 2. Raccolta eventi: `eventi 21 -> 24` dopo il riavvio di Fluent Bit
**La causa.** All'avvio il collettore è pronto dopo Fluent Bit. Le righe scritte nel frattempo restano in coda e Fluent Bit riprova con attese crescenti. La prova contava gli eventi mentre alcune righe erano ancora in coda, e il riavvio le faceva consegnare. Riprodotto 3 volte su 3 accendendo il collettore in ritardo (22 -> 30, 18 -> 30, 21 -> 30). Nessun evento perso né doppio.

**Cosa cambia:**
- `log-shipper/fluent-bit.conf`: `scheduler.base 1` e `scheduler.cap 5`. Se il collettore si interrompe, gli eventi arrivano pochi secondi dopo il suo ritorno. I valori predefiniti sono 5 e 2000 secondi.
- `raccolta-eventi.sh`: prima del confronto aspetta che il numero di eventi sia fermo da 10 secondi. Se qualcosa non torna, elenca gli eventi in più.

### 3. La prova dei doppioni non provava i doppioni
Il riavvio da solo non fa rileggere nessuna riga, e il conteggio degli `event_id` ripetuti dava sempre 0 perché `event_id` è chiave primaria. Ora la prova cancella il segno di lettura di Fluent Bit, controlla che tutte le righe vengano rimandate e che il numero di eventi non cambi.

Controprova: con un collettore modificato per dare `event_id` casuali, la prova vecchia passava; la nuova fallisce (21 -> 42).

### 4. Password di login nel log del database esca (RS17)
Il ruolo `panel_app` registra ogni query, e con le query registrava anche i parametri: utente e password digitati nel login del pannello finivano in chiaro in `postgresql.json`. Non arrivavano al database degli eventi. Ora `log_parameter_max_length = 0` toglie i valori; la SQL injection resta nel log per intero, perché è nel testo della query.

`web-db.sh` lo controlla (sezione 10b): prima della correzione falliva su `admin123`.

Chi ha già il laboratorio acceso deve ricreare il database esca: `bash scripts/reset-esche.sh`, dopo `docker compose build db-trap`. Le righe già scritte nel volume `db-logs` restano.

### 5. Eventi persi mentre il collettore si avvia
Il server web del collettore risponde qualche secondo prima che i token siano nel database. In quella finestra dava 401 anche ai token giusti, e Fluent Bit su un 401 scarta le righe senza rimandarle ("chunk will not be retried"). Trovato lanciando `raccolta-eventi.sh` sul Mac: "nessun evento arriva al collettore". Riprodotto rallentando l'avvio di 8 secondi.

Ora `/ingest` e `/health` rispondono 503 finché l'avvio non è completo, e Fluent Bit rimanda le righe. Test nuovo: `IngestControllerStartupTest`. In più `raccolta-eventi.sh` fallisce se Fluent Bit scarta anche un solo blocco.

**Per Libera:** ho cambiato il tuo `IngestController`; il formato degli eventi e le altre risposte sono uguali.

### 6. README
Nuova sezione "Cosa si registra e cosa no": spiega la decisione n. 1 (flusso del terminale, non singoli comandi) e il limite delle password digitate dentro la shell.

### Prove
- `./mvnw verify`: tutti i moduli passano (18, 55, 33, 33 e 45 test).
- `raccolta-eventi.sh`: 18 OK, 2 volte su 2, e 18 OK anche con l'avvio del collettore rallentato.
- `tests/collector/compose.sh`: 14 OK.
- `web-db.sh`: 13 OK. `git-pipeline.sh`: 11 OK. `ssh-honeytoken.sh`: 7 OK. `correlazione.sh`: 10 OK.
- `tests/hardening/check.sh`: 13 OK. `tests/isolation/check.sh`: 105 OK.

### Cosa resta rosso
In `ci` restano i job `dipendenze` (il modulo `api` non è nel progetto Maven) e `dashboard` (manca `dashboard/package.json`): non dipendono da questa PR.
