# Decoy

Sistema di deception per il rilevamento delle intrusioni (Ingegneria del Software, Politecnico di Bari, A.A. 2026/2027).

## Requisiti
- Docker Desktop (con Compose v2) con Docker Engine 28 o successivo: le reti delle esche sono
  "isolated", un'opzione che le versioni precedenti non conoscono (`docker version` la mostra
  alla voce Server → Engine → Version)
- Java 21 (Eclipse Temurin)
- Git

Maven non va installato: si usa il wrapper `./mvnw`.

## Prima di partire: il file `.env`
```bash
bash scripts/avvia.sh        # crea il .env se manca, controlla il computer e avvia tutto
```
`scripts/genera-env.sh` riempie il `.env` con valori casuali (RS8). `scripts/avvia.sh` su Linux non parte se
manca `userns-remap` (RS12): il root di un'esca sarebbe root anche sul computer. Chi preferisce fare a mano può
copiare `.env.example` in `.env` e cambiare le password.

Il file `.env` non va su Git. **Dopo ogni `git pull` confronta il tuo `.env` con `.env.example`**:
se sono comparse variabili nuove (per esempio quelle del database esca), aggiungile, altrimenti
`docker compose` si ferma con il messaggio "copia .env.example in .env".
Fanno eccezione le variabili del collettore (`EVENTS_DB_PASSWORD`, `COLLECTOR_TOKEN_*`): se
mancano `docker compose` parte lo stesso, ma il database eventi non si crea e le sorgenti senza
token restano spente (lo dice `docker compose logs collector`).

`./mvnw verify` ha bisogno di Docker acceso: i test del pannello web avviano un PostgreSQL vero.
Con Docker spento i test **falliscono** (non vengono saltati): è voluto, così un `BUILD SUCCESS`
vuol dire sempre che i test sono stati eseguiti davvero.

## Comandi principali
```bash
./mvnw verify                          # compila e lancia i test Java (serve Docker acceso)
docker compose up -d --build           # avvia esche e servizi
bash tests/e2e/ssh-recording.sh        # prova end-to-end della registrazione SSH
bash tests/e2e/web-db.sh               # prova end-to-end pannello web e database esca
bash tests/e2e/git-pipeline.sh         # prova end-to-end Gitea esca e honeytoken HT-02
bash tests/e2e/ssh-honeytoken.sh       # prova end-to-end esca SSH e honeytoken HT-03
bash tests/e2e/raccolta-eventi.sh      # attacco sulle 4 esche -> eventi nel database (Fluent Bit)
bash tests/e2e/correlazione.sh         # tre visitatori -> allarmi con il percorso, nessuno per la navigazione normale
bash tests/collector/db-schema.sh      # database eventi da zero con gli esempi dello schema
bash tests/collector/compose.sh        # collettore nel docker-compose: token, reti, eventi
bash tests/isolation/check.sh          # prova di confinamento delle esche
bash tests/hardening/check.sh          # privilegi, limiti di risorse, ripristino
bash scripts/reset-esche.sh            # ripristino delle esche dopo una catena d'attacco
docker compose down -v                 # spegne tutto e cancella i volumi
```

## Honeytoken nelle esche
Ogni honeytoken apre un ruolo del database esca creato solo per lui: nel log del database il nome
del ruolo dice quale token è stato usato e, quindi, in quale esca l'attaccante l'ha trovato.

| Token | Dove lo trova l'attaccante | Cosa apre | Uso riconosciuto da |
|---|---|---|---|
| HT-01 | pannello web, documento `accesso-db-backup.txt` | ruolo `backup` | log del DB: `connection authorized` di `backup` |
| HT-02 | Gitea esca, cronologia di `infra/deploy-pipeline` | ruolo `ci_deploy` | log del DB: `connection authorized` di `ci_deploy` |
| HT-03 | esca SSH, `/opt/backup/backup.conf` (riga `DB_PASSWORD`) | ruolo `backup_job` | log del DB: `connection authorized` di `backup_job` |

I valori arrivano all'avvio dal `.env` (in seguito dal catalogo honeytoken), mai dalle immagini:
lo verifica `tests/hardening/check.sh` (sezione 1b), che li cerca nel file system e nella
configurazione di ogni immagine.

## Cosa si registra e cosa no
- **Esca SSH:** il proxy registra il flusso del terminale, cioè quello che l'attaccante vede e
  scrive, con i tempi (decisione n. 1). Durante la sessione manda anche al collettore ogni riga
  digitata e l'output (RF31); con il completamento da tastiera il testo completo è nell'output. La
  registrazione completa è il file `.cast`.
- **Password di login:** quelle provate sull'esca SSH e sul pannello non finiscono negli eventi né
  nel log del database (RS17). Lo provano `ProxyServerTest` e `web-db.sh`. Il login del pannello è
  vulnerabile di proposito (RF27) e la password fa parte della query: per questo le query del pannello
  non vanno nel log del database. Se la SQL injection è nel campo password, l'evento lo segnala senza
  riportarne il testo.
- **Conservazione (RS15):** `EVENTS_RETENTION` nel `.env` (per esempio `P90D`) vale per eventi, sessioni e
  registrazioni. Di base non si cancella nulla.
- **Password digitate DENTRO la shell** (a un `sudo`, in `PGPASSWORD=...`, `mysql -p...`, `curl -u ...`): il
  proxy le sostituisce con `[nascosto]` prima di scrivere, sia negli eventi sia nella registrazione (RS17).
  Comandi, output e tempi restano tutti; gli honeytoken restano leggibili perché sono la prova del furto. Una
  password scritta in una forma che non si distingue dal testo comune non si riconosce: le forme gestite sono
  in `CredentialText`. Lo prova `ssh-recording.sh`, punto 8.

## Integrazione continua
Un file in `.github/workflows/` per responsabile:
- `e2e.yml` (Roberta): test dell'orchestratore e catene d'attacco;
- `isolation.yml` (Teodora): shellcheck, confinamento, hardening ed e2e di esca SSH, pannello,
  database e Gitea. Gira per ogni commit di `main`; nelle pull request solo se cambiano esche,
  compose o test. Si può lanciare a mano dalla scheda Actions ("Run workflow");
- `eventi.yml` (area di Libera): schema evento, database eventi e collettore (test Java e prova
  nel docker-compose); la raccolta end-to-end con Fluent Bit è nel job e2e di `isolation.yml`;
- `ci.yml` (Arianna, quando ci sarà): build, coverage e analisi statica.

Ogni prova ha un progetto Compose e una sottorete propri, così si possono lanciare insieme:
laboratorio `10.89.0.0/29`, `ssh-recording` `.1`, catene `.2`, hardening `.3`, `web-db` `.4`,
`git-pipeline` `.5`, confinamento in CI `.6`, `ssh-honeytoken` `.7`, `raccolta-eventi` `.8`, `runner-confinato` (Roberta) `.9`, `correlazione` `.10`,
`dashboard` `.11`. La rete delle esche nelle catene usa `10.89.32.0/24`.
