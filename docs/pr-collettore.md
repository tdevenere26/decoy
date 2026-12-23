## Collettore degli eventi: autenticazione per sorgente e prime tre esche (passo 8)

Il collettore riceve le righe di log grezze delle esche, le traduce nell'evento comune e le salva
nel database eventi. Questa PR copre pannello web, database esca e Gitea; il proxy SSH e Fluent
Bit arrivano nelle PR successive.

### Cosa fa
- `POST /ingest` con `Authorization: Bearer <token>`: un token per sorgente (RS3), nel database
  solo come impronta SHA-256. **trap_id e trap_type vengono dal token, mai dalla riga**: un
  attaccante che scrive testo nel pannello o nel database non può far risultare un evento come
  proveniente da un'altra esca.
- Un adattatore per tipo di esca (RF2) traduce la riga; poi controllo sullo schema evento comune
  e salvataggio. `event_id` deriva dalla riga: un invio ripetuto non crea doppioni.
- Uso di HT-01/02/03: dal log del database esca, solo dopo un login riuscito con il ruolo del
  token ("connection authorized"), con la posizione presa dal catalogo honeytoken.
- Traffico dell'esca stessa ignorato: connessioni locali del database e del pannello web.
- Limiti: 401 senza token, 413 oltre 1 MB o 1000 righe, 400 se il corpo non è un array JSON.
- `docker-compose.yml`: `collector` (mgmt-net + events-net) ed `events-db` (solo events-net),
  privilegi minimi, nessuna capability, limiti di risorse. Variabili nuove in `.env.example`.

### Prove
- `./mvnw -pl common,collector -am verify`: 37 test. Gli adattatori usano righe di log **vere**
  delle esche, raccolte dopo un attacco di prova sul laboratorio.
- `bash tests/collector/compose.sh`: 14 OK. 401 senza token, righe vere -> 8 + 4 + 3 eventi con
  l'origine giusta, HT-01/02/03, nessun doppione, collettore irraggiungibile dalla rete delle
  esche, database eventi irraggiungibile dalla rete di gestione, cambio di token.
- `tests/hardening/check.sh` controlla anche le due immagini nuove e i token del collettore.

### Per chi ha già il laboratorio
Aggiungere al proprio `.env` le righe nuove di `.env.example` (`EVENTS_DB_PASSWORD`,
`COLLECTOR_TOKEN_*`), poi `docker compose up -d --build`.
