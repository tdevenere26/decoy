# Contributo M1 (Teodora De Venere): esche, proxy SSH, raccolta dei log, isolamento, hardening

Testo per i capitoli 4–7 della relazione. Ogni affermazione corrisponde a codice del repository
o a una prova eseguita; gli esiti con SHA e data sono nel capitolo 6. Dove una cosa non è
dimostrata, è scritto.

> Base: `main` = `c6ba0e8` (dopo la PR #20), ramo `m1/chiusura` con le correzioni T1–T3.
> Aggiornato il 28/12/2026 con RF4, RF7, RF26, RF27, RF31 e RS15. La tabella dei requisiti in fondo al
> capitolo 7 segue il documento ufficiale (Requisiti-Sistema). La sezione "Esiti" riguarda il commit
> indicato lì: per la versione finale valgono gli esiti della CI.

## Capitolo 4 – Architettura e reti effettive

### 4.1 Componenti M1

| Servizio | Immagine | Cosa fa |
|---|---|---|
| `ssh-trap` | Debian 12, OpenSSH vero | esca SSH: shell reale, utenti e file inventati, honeytoken HT-03 in `/opt/backup/backup.conf` |
| `ssh-proxy` | Java 21, Apache MINA SSHD | unico ingresso SSH (`srv-backup-01:22`): inoltra all'esca e registra le sessioni fuori dall'esca |
| `web-panel` | Spring Boot | pannello "gestionale" esca (`intranet.local`), con vulnerabilità intenzionali; documento con HT-01 |
| `db-trap` | PostgreSQL 17 | database esca (`db-prod.internal`) con dati finti e ruoli honeytoken |
| `git-trap` | Gitea 1.27.3 rootless | server Git esca (`git.corp.local`); HT-02 nella cronologia di un repository |
| `log-shipper` | Fluent Bit 5.2.2 | legge i log delle esche dai volumi in sola lettura e li manda al collettore (M3) |
| `mgmt-canary` | busybox | segnaposto sulla rete di gestione, usato solo dalle prove di isolamento |

Collettore e database eventi (`collector`, `events-db`) sono di Libera (M3); orchestratore e
attaccante di prova (`orchestrator`, `attacker`) di Roberta (M2); API e dashboard di Arianna (M4).

### 4.2 Reti (da `docker-compose.yml`, controllate da `tests/isolation/check.sh`)

Tutte le reti sono `internal: true` con `gateway_mode_ipv4: isolated` (Docker Engine ≥ 28) e
IPv6 spento: nessun container ha una rotta di default e l'host non ha indirizzi sulle reti.

| Rete | Servizi | Scopo |
|---|---|---|
| `decoy-net` | esche, proxy, attaccante, orchestratore | la "rete aziendale" vista dall'attaccante |
| `ssh-backend` | `ssh-proxy`, `ssh-trap` | solo proxy ↔ esca SSH: sshd ascolta solo qui |
| `mgmt-net` | `collector`, `log-shipper`, `mgmt-canary` | gestione: nessuna esca, nessun proxy, nessun runner |
| `events-net` | `collector`, `events-db` | solo collettore ↔ database eventi |

Dopo la correzione T2 il proxy SSH **non** è più su `mgmt-net`: non si collega al collettore
(gli eventi passano dal volume `ssh-logs`) ed è il servizio esposto all'attaccante.

**Differenze dal modello UML da dichiarare.** Il modello prevedeva che il proxy aprisse una
connessione verso il collettore e che i log delle altre esche arrivassero tramite il demone
Docker. Nell'implementazione proxy ed esche scrivono su volumi dedicati e Fluent Bit li legge in
sola lettura: nessuna connessione dalle esche o dal proxy verso la gestione.

### 4.3 Volumi

| Volume | Scrive | Legge | Nota |
|---|---|---|---|
| `recordings` | `ssh-proxy` | (API M4, in sola lettura, quando integrata) | registrazioni asciicast `.cast` |
| `ssh-logs` | `ssh-proxy` | `log-shipper` (ro) | eventi JSON lines delle sessioni SSH |
| `web-logs` / `db-logs` / `git-logs` | la rispettiva esca | `log-shipper` (ro) | log delle esche |
| `shipper-state` | `log-shipper` | — | posizione di lettura e righe non ancora consegnate |
| `proxy-hostkey` | `ssh-proxy` | — | chiave host del proxy |

Nessuna esca monta `recordings`, `ssh-logs` o i volumi della raccolta: lo controllano
`check.sh` (configurazione e container avviati) e `ssh-recording.sh` (punto 6, da root nell'esca).

## Capitolo 5 – Implementazione

### 5.1 Esca SSH e proxy di registrazione

- Shell reale: OpenSSH di Debian; utenti creati all'avvio da `DECOY_USERS`, nessuna password
  nell'immagine; forwarding e sftp disattivati sia nel proxy sia in `sshd_config`.
- Il proxy accetta la connessione dell'attaccante, apre la stessa sessione sull'esca con le stesse
  credenziali e copia i byte nei due sensi. Annuncia lo stesso banner dell'esca
  (`SSH-2.0-OpenSSH_9.2p1 Debian-2+deb12u10`), confrontato a ogni esecuzione di `ssh-recording.sh`.
- **Due uscite diverse, da non confondere:**
  1. la *registrazione* (`recordings/*.cast`, formato asciicast v2): tutto l'input e l'output del
     terminale con i tempi. Sopravvive alla cancellazione della history nell'esca e al root
     nell'esca (punto 6 di `ssh-recording.sh`: sha256 invariato);
  2. gli *eventi normalizzati* (`ssh-logs/events.jsonl`): `ssh.auth.failed`, `ssh.auth.success`,
     `ssh.session.open`, `ssh.session.close` con IP, versione del client, utente, nome della
     registrazione, comando (per `exec`) e codice d'uscita. **Mai la password.** Fluent Bit li porta
     al collettore.
  3. gli *eventi dal vivo* (RF31): `ssh.input` (ogni riga digitata) e `ssh.output` (ogni 500 ms, in pezzi
     da 2000 caratteri, niente tagliato), con un numero progressivo. Nel collettore diventano
     `ssh_command`. La riga digitata dopo una richiesta di password è `[nascosto]`.
- Ambiente credibile (RF26): job in `/etc/cron.d` e crontab di `admin`, `cron` e `nginx` in esecuzione. La
  pagina di stato risponde solo su `127.0.0.1`: su `decoy-net` si raggiungerebbe senza il proxy. Il job
  del backup è sospeso, altrimenti userebbe HT-03 da solo e aprirebbe un allarme falso.
- Conservazione delle registrazioni configurabile (`EVENTS_RETENTION`, RS15), applicata dal proxy.

### 5.2 Pannello web e database esca

- Login con query concatenata (RF27); dopo l'accesso: ricerca clienti, documenti, download.
- Vulnerabilità **intenzionali e confinate** nel laboratorio: SQL injection nel login e nella ricerca clienti
  (`/clienti`), path traversal nel download (`/documenti/scarica`), che legge i file del container
  esca tranne `/proc`, `/sys`, `/app` e la cartella degli eventi (404).
- HT-01: credenziali di un ruolo del database in un documento del pannello. HT-02 (Gitea) e HT-03
  (esca SSH) aprono altri ruoli dello stesso database. Tutti i valori arrivano all'avvio da `.env`
  e sono sintetici.
- Ruoli: `panel_app` solo `SELECT`; i ruoli honeytoken leggono ma non scrivono; il superuser è
  rifiutato dalla rete; limiti di connessioni e di file temporanei.
- La password digitata al login fa parte della query: per questo le query del ruolo `panel_app`, anche
  quelle sbagliate, non vanno nel log del database (`log_statement = none`, `log_min_messages = fatal`;
  controllo 10b di `web-db.sh`). La SQL injection è per intero negli eventi del pannello; se è nel campo
  password l'evento porta solo `password_injection: true`.
- HT-04: credenziali dell'account SSH `svc-backup` in un secondo documento (RF4).

### 5.3 Gitea esca

- Repository privato `infra/deploy-pipeline`, leggibile dall'utente `deploy` (password trovata
  nell'esca SSH); nella cronologia un commit con la password del database (HT-02).
- `deploy` non può creare repository, organizzazioni o pacchetti; push rifiutato.
- **Correzione T1.** A ogni avvio l'esca si prepara con un Gitea temporaneo. Prima della correzione
  quel Gitea, nonostante il commento, ascoltava su tutte le interfacce (le variabili `GITEA__` date
  al solo comando `gitea web` vengono ignorate; verificato: `0.0.0.0:3000` durante la preparazione) e
  scriveva nei log dell'esca, che per questo venivano svuotati a ogni avvio: dopo un riavvio, una
  ricreazione o `reset-esche.sh` si perdevano le righe non ancora raccolte; inoltre Fluent Bit poteva
  leggere gli accessi della preparazione prima che il file venisse svuotato (non misurato sulla
  versione precedente). Ora la preparazione usa una copia di `app.ini` con
  `HTTP_ADDR = 127.0.0.1` e i log in una cartella temporanea, cancellate alla fine; gli hook dei
  repository vengono rigenerati con la configurazione vera; `access.log` e `gitea.log` vengono solo
  creati se mancano, mai svuotati, con permessi 0644 per Fluent Bit.

### 5.4 Raccolta dei log

Fluent Bit (`log-shipper`) legge i quattro log dai volumi in sola lettura, gira senza capability e
invia al collettore con un token per sorgente; tiene la posizione di lettura e le righe non
consegnate nel volume `shipper-state`. Se il collettore non risponde (503 all'avvio, o spento) le
righe aspettano e vengono rimandate (attesa tra i tentativi limitata a pochi secondi:
`scheduler.base 1`, `scheduler.cap 5`); un 4xx invece le scarterebbe, per questo il collettore risponde 503 finché non ha caricato i token (PR #20).

### 5.5 Hardening e ripristino

- Tutti i servizi: `cap_drop: ALL` (l'esca SSH riaggiunge solo le capability che servono a sshd),
  `no-new-privileges`, limiti di CPU, RAM e processi, nessun socket Docker né cartelle dell'host.
- `scripts/reset-esche.sh` salva i reperti in `evidenze/` (esclusa da Git), ricrea le esche con
  volumi dati nuovi e cancella quelli vecchi; i volumi con le evidenze restano. Si lancia dall'host,
  dopo ogni catena: oggi nessuna catena lo chiama in automatico (integrazione con M2 da fare).

## Capitolo 6 – Validazione

Le prove girano in progetti Compose separati, con sottoreti proprie, dati sintetici e nessun
servizio esterno. Esiti sul ramo `m1/chiusura` (vedi tabella in fondo a questo file, sezione
"Esiti"). Gli esiti dell'audit del 27/12 su `a18e6cc`/`c6ba0e8` sono un confronto, non questi.

Cosa dimostra ogni prova:

| Prova | Dimostra |
|---|---|
| `./mvnw -pl ssh-proxy,traps/web-panel -am verify` | proxy (registrazione, eventi senza password, forwarding rifiutato) e pannello (login, ricerca, documenti, eventi) a livello di unità e integrazione |
| `tests/e2e/ssh-recording.sh` | banner uguale all'esca; esca raggiungibile solo dal proxy; registrazione completa anche dopo la cancellazione della history; root nell'esca non vede né altera registrazioni ed eventi |
| `tests/e2e/ssh-honeytoken.sh` | HT-03 nell'esca, leggibile e utilizzabile solo in lettura; nessun token nell'immagine o nell'ambiente; rotazione dopo il ripristino |
| `tests/e2e/web-db.sh` | catena pannello → database con HT-01; SQL injection e path traversal confinati; log del database senza password |
| `tests/e2e/git-pipeline.sh` | catena SSH → Gitea → HT-02 → database; eventi di Gitea; log non svuotati dopo riavvio e ricreazione (T1) |
| `tests/e2e/raccolta-eventi.sh` | dalle quattro esche agli eventi nel database senza invii a mano; nessun doppione; righe a collettore spento recuperate, anche con Gitea ricreato (T1) |
| `tests/isolation/check.sh` | confini di rete (esche, proxy, attaccante) verso gestione, raccolta, host e Internet, con controlli positivi; reti e volumi di ogni servizio (T2, T3) |
| `tests/hardening/check.sh` | privilegi, limiti (fork bomb), ripristino con evidenze conservate |

## Capitolo 7 – Limiti e sviluppi futuri

1. **Comandi della shell.** Le righe digitate arrivano al collettore con Backspace e Ctrl-U già
   applicati; il testo completato con Tab si vede nell'output, non nella riga. La registrazione completa è il file `.cast`.
2. **Dati digitati.** Le password vere sono nascoste in eventi e registrazioni prima della scrittura
   (RS17), ma solo nelle forme riconoscibili (`CredentialText`). Il resto di ciò che l'attaccante scrive
   resta nella registrazione: accesso al replay, conservazione e cancellazione vanno protetti (M4, M3).
   Se il proxy viene ucciso si perde la riga non ancora finita.
3. **Root nell'esca** può alterare o forgiare i log della propria esca (pannello, database, Gitea):
   il token per sorgente garantisce da quale esca arriva una riga, non che sia vera. Le sessioni SSH
   sono l'eccezione: registrazione ed eventi li scrive il proxy, fuori dall'esca.
4. **Vulnerabilità intenzionali** (SQL injection, path traversal) esistono solo nel laboratorio
   confinato; il path traversal legge qualunque file del container esca tranne le eccezioni
   elencate.
5. **Honeytoken** sintetici; catalogo, rotazione e revoca da un capo all'altro dipendono dal
   collettore (M3): oggi i valori arrivano dal `.env`.
6. **Banner SSH.** Il banner del proxy è fisso e l'esca installa OpenSSH senza fissarne la versione
   (per ricevere gli aggiornamenti di sicurezza): se Debian aggiorna il pacchetto, `ssh-recording.sh`
   fallisce al punto 1 e il banner va aggiornato. È un controllo, non un allineamento automatico.
7. **Gitea, login sbagliato:** `access.log` registra IP e 401 ma non il nome utente, che è solo in
   `gitea.log` (non letto da Fluent Bit). Da decidere con M3.
8. **Pipeline (RF19).** Un runner nello stesso container di Gitea esegue da solo il workflow `verifica`
   a ogni creazione dell'esca; la catena C ne controlla l'esito. Il workflow `deploy`, che usa HT-02, non parte
   da solo di proposito: sarebbe un uso legittimo di un honeytoken e aprirebbe un allarme falso.
9. **RS12 su Linux.** Per non avere root sull'host serve `userns-remap`, un'impostazione di Docker che il
   progetto documenta e prova in CI ma non può imporre (vedi `tests/isolation/README.md`).

### Requisiti M1: stato

Da confrontare con il testo ufficiale. "Provato" = coperto da una prova del capitolo 6 passata sul
ramo indicato.

| Req. | Stato |
|---|---|
| RF3, RF22 (pannello e database veri) | provato (`web-db.sh`) |
| RF4 (login SSH con honeytoken) | provato: HT-04 (`ssh-honeytoken.sh`, `raccolta-eventi.sh`) |
| RF5 (registrazione delle sessioni) | provato (`ssh-recording.sh`); replay in M4 |
| RF7 (honeytoken in repository, segreti, configurazione) | provato (`git-pipeline.sh`, `ssh-honeytoken.sh`) |
| RF19 (pipeline avviata da sola) | provato: workflow eseguito dal runner (`git-pipeline.sh`, catena C) |
| RF26 (ambiente credibile) | provato (`ssh-honeytoken.sh`, passo 8) |
| RF27 (vulnerabilità reali in due esche) | provato: pannello web (`web-db.sh` 2b, catena A) e sito interno dell'esca SSH (`ssh-honeytoken.sh`, punto "RF27", catena B) |
| RF31 (comandi e output in tempo reale) | provato (`ProxyServerTest`, `raccolta-eventi.sh`) |
| RS1, RS7 (niente Internet, confinamento) | provato (`check.sh`) |
| RS12 (non privilegiati, non root sull'host) | provato (`hardening/check.sh`); su Linux con `userns-remap`, in CI (limite 9) |
| RS13, RS14 (limiti, ripristino dopo ogni catena) | provato (`hardening/check.sh`, `chains.sh`) |
| RS15 (conservazione) | provato per le registrazioni (`RecordingRetentionTest`) e per gli eventi (M3) |
| RS17 (mascheramento) | provato per eventi, registrazioni e log del database (`ssh-recording.sh` 8, `web-db.sh`) |
| RNF1, RNF2 | misurati: esca → database 0,3 s (`raccolta-eventi.sh`), dashboard entro 3 s (`dashboard.sh`), avvio 15 s (`chains.sh`) |

## Slide M1 (per la presentazione di gruppo)

**Slide 1 – Esche e confini**
- Quattro esche reali in container: SSH (OpenSSH), pannello web, PostgreSQL, Gitea; dati finti.
- Unico ingresso SSH dal proxy: registrazione completa fuori dall'esca.
- Reti interne e isolate: esche ↔ gestione e raccolta mai collegate; log su volumi letti in sola
  lettura da Fluent Bit.
- Honeytoken HT-01/02/03 portano al database esca, HT-04 all'esca SSH.

**Slide 2 – Prove e limiti**
- 8 prove automatiche (unità, e2e, isolamento, hardening), ognuna con controlli positivi.
- Root nell'esca non vede né altera registrazioni ed eventi SSH.
- Log non persi a collettore spento, nessun doppione, nessuna password negli eventi.
- Limiti: dati digitati nelle registrazioni, log delle esche alterabili dal root dell'esca.

## Scaletta della demo (circa 2 minuti, laboratorio locale)

1. `docker compose up -d` e `docker compose ps`: esche, proxy, raccolta.
2. Dall'attaccante di prova: login SSH su `srv-backup-01`, `cat /opt/backup/backup.conf`, `history -c`.
3. Mostrare che il file `.cast` esiste nel proxy e contiene la sessione (senza mostrare password).
4. Mostrare l'evento nel database eventi (tipo, IP, utente, nessuna password).
5. Dall'esca, da root: `ls /recordings` → non esiste.
6. `bash scripts/reset-esche.sh`: esca ricreata, evidenze salvate.
Usare solo le credenziali di prova generate per la demo; non mostrare `.env` né valori degli
honeytoken.

## Esiti

Eseguiti il 28/12/2026 tra le 10:23 e le 10:31 sul commit `ecd8b81` del ramo `m1/chiusura` (base
`c6ba0e8`), su Linux x86_64 con Docker 29.10.2 e Compose v5.8.1, in una copia di lavoro dove i
Dockerfile ricevono in più solo le impostazioni del proxy di rete dell'ambiente di prova (nessun
cambiamento al comportamento delle esche). I commit successivi a `ecd8b81` cambiano solo
documentazione e `tests/isolation/report.md`. Ogni prova ha il suo progetto Compose e la sua
sottorete; tutte le credenziali sono generate dagli script.

| Prova | Durata | Uscita | Conteggi | Esito |
|---|---|---|---|---|
| `./mvnw -B -pl ssh-proxy,traps/web-panel -am verify` | 34 s | 0 | proxy 33 test, pannello 33 test, 0 falliti | PASS |
| `bash tests/e2e/ssh-recording.sh` | 24 s | 0 | 9 OK | PASS |
| `bash tests/e2e/ssh-honeytoken.sh` | 23 s | 0 | 7 OK | PASS |
| `bash tests/e2e/web-db.sh` | 26 s | 0 | 13 OK | PASS |
| `bash tests/e2e/git-pipeline.sh` | 29 s | 0 | 12 OK (compreso il nuovo passo 10) | PASS |
| `bash tests/e2e/raccolta-eventi.sh` | 112 s | 0 | 19 OK (compreso il nuovo passo 5b), 24 eventi, nessun doppione | PASS |
| `bash tests/isolation/check.sh` (variabili del job `confinamento`) | 80 s | 0 | 187 OK, 0 FAIL | PASS |
| `bash tests/hardening/check.sh` | 113 s | 0 | 13 OK | PASS |

Prove che le nuove verifiche scoprono i difetti (eseguite e poi annullate, non nel ramo):
- `git-pipeline.sh` con l'`entrypoint.sh` di `c6ba0e8`: uscita 1, «dopo il riavvio manca l'accesso
  anonimo registrato prima: il log è stato svuotato»;
- `check.sh` con il proxy di nuovo su `mgmt-net`: uscita 1, 8 FAIL (il proxy raggiunge
  `mgmt-canary` e il collettore per nome e per IP, risolve `log-shipper`, reti non conformi).

Esiti di confronto (audit del 27/12, non rieseguiti qui): 105 controlli di isolamento, 18 della
raccolta, 13 di web/DB su `c6ba0e8`. I numeri cambiano perché le prove ora controllano di più.
Non verificati in questa sessione: le esecuzioni su GitHub Actions del ramo e Docker Desktop sul Mac.
